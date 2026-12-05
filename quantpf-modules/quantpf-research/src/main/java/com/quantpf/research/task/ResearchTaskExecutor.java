package com.quantpf.research.task;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.quantpf.common.dify.DifyResult;
import com.quantpf.domain.entity.AiResearchDraft;
import com.quantpf.domain.entity.DifyInvocation;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.entity.ResearchTaskRun;
import com.quantpf.domain.enums.AiDraftValidationStatus;
import com.quantpf.domain.enums.DraftKind;
import com.quantpf.domain.enums.DraftReviewStatus;
import com.quantpf.domain.enums.ResearchTaskStatus;
import com.quantpf.domain.enums.ResearchTaskType;
import com.quantpf.domain.enums.TaskRunStatus;
import com.quantpf.domain.event.ResearchTaskCompletedEvent;
import com.quantpf.domain.persistence.mapper.AiResearchDraftMapper;
import com.quantpf.domain.persistence.mapper.ResearchTaskMapper;
import com.quantpf.domain.persistence.mapper.ResearchTaskRunMapper;
import com.quantpf.research.agent.AgentRunRecorder;
import com.quantpf.research.brief.INewsBriefService;
import com.quantpf.research.config.ResearchProperties;
import com.quantpf.research.dify.DifyInvocationRecorder;
import com.quantpf.research.dify.DifyProgressCache;
import com.quantpf.research.dify.DifyWorkflowClient;
import com.quantpf.research.fact.FactChainAssembler;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import com.quantpf.research.validation.DraftValidationChain;
import com.quantpf.research.validation.DraftValidationContext;
import com.quantpf.research.validation.DraftValidationResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 研究任务执行编排器（《详设_2 代码落地指导文档》§1.6 调用时序铁律 / §2.3 / §2.7-4~8）。
 *
 * <p>核心编排：QUEUED→RUNNING（枚举转移表校验，CAS 条件更新防并发双跑）→
 * <strong>先写 DifyInvocation(INITIATED) + ResearchTaskRun 再调 DifyWorkflowClient（远程调用必须在事务外，
 * 分段小事务）</strong>→ 收到输出写 AiResearchDraft（draft_kind 按任务类型 DIFY/TA_DEBATE/TA_RISK/BRIEF）→
 * DraftValidationChain 六重校验 → 通过则交 FactChainAssembler 生成 claim/thesis/prediction/counter_evidence →
 * 状态推进 DRAFT_RECEIVED→VALIDATING→RESEARCHING→COMPLETED；
 * 失败按错误分类置 RETRYABLE（未超 max_retry 经延迟重入队）或 NEEDS_REVIEW/FAILED。</p>
 *
 * <p>完成/失败发布 ResearchTaskCompletedEvent（通知由 ResearchTaskCompletedListener 统一执行，避免双发）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResearchTaskExecutor {

    /** 错误码提取（QPF-XXX-nnn） */
    private static final Pattern ERROR_CODE = Pattern.compile("(QPF-[A-Z]+-\\d+)");

    /** 未分类异常兜底错误码 */
    private static final String FALLBACK_ERROR_CODE = "QPF-RESEARCH-099";

    /** error_message 列长度（VARCHAR(1000)） */
    private static final int ERROR_MESSAGE_MAX = 1000;

    private final ResearchTaskMapper taskMapper;
    private final ResearchTaskRunMapper runMapper;
    private final AiResearchDraftMapper draftMapper;
    private final DifyWorkflowClient difyWorkflowClient;
    private final DifyInvocationRecorder invocationRecorder;
    private final DifyProgressCache progressCache;
    private final DraftValidationChain validationChain;
    private final FactChainAssembler factChainAssembler;
    private final INewsBriefService newsBriefService;
    private final AgentRunRecorder agentRunRecorder;
    private final ResearchTaskQueue taskQueue;
    private final ResearchProperties researchProperties;
    private final ApplicationEventPublisher eventPublisher;
    private final Snowflake snowflake;
    private final com.quantpf.research.context.ResearchContextProvider contextProvider;
    private final com.quantpf.research.seminar.SeminarExecutionOwnership seminarOwnership;

    /**
     * 异步执行入口（Redis 队列降级路径使用；正常路径由队列消费线程直接调 {@link #execute}）。
     *
     * @param taskId 研究任务主键
     */
    @Async
    public void executeAsync(Long taskId) {
        execute(taskId);
    }

    /**
     * 同步执行编排（调用方必须处于异步/队列消费线程；Dify 远程调用不在任何事务内）。
     * <p>方法内部消化一切异常（失败分类落库），永不向队列消费线程外抛。</p>
     *
     * @param taskId 研究任务主键
     */
    public void execute(Long taskId) {
        if (taskId == null) {
            return;
        }
        ResearchTask task = taskMapper.selectById(taskId);
        if (task == null) {
            log.error("任务不存在，跳过执行：taskId={}", taskId);
            return;
        }
        if (seminarOwnership.bound(taskId)) return;
        ResearchTaskStatus queued = parseStatus(task.getStatus());
        if (queued != ResearchTaskStatus.QUEUED) {
            // 重复消息/已取消/已补偿处理：静默跳过（状态机幂等）
            log.info("任务非 QUEUED 状态（当前 {}），跳过执行：taskId={}，taskCode={}",
                task.getStatus(), taskId, task.getTaskCode());
            return;
        }
        // CAS 状态迁移 QUEUED→RUNNING（条件更新防并发双跑）
        if (!casTransition(task, ResearchTaskStatus.QUEUED, ResearchTaskStatus.RUNNING,
            w -> w.set(ResearchTask::getStartedAt, LocalDateTime.now()))) {
            return;
        }
        task.setStatus(ResearchTaskStatus.RUNNING.name());
        progressCache.update(taskId, ResearchTaskStatus.RUNNING.name(), "DIFY_CALL", 30, "Dify Workflow 运行中");
        log.info("任务开始执行：taskId={}，taskCode={}，taskType={}，retryCount={}",
            taskId, task.getTaskCode(), task.getTaskType(), task.getRetryCount());

        long startedMillis = System.currentTimeMillis();
        DifyInvocation invocation = null;
        ResearchTaskRun run = null;
        try {
            ResearchTaskPolicy.requireExecutable(task.getTaskType());
            // 1) 路由解析（未登记类型 QPF-DIFY-001 快速失败）
            String workflowName = difyWorkflowClient.resolveWorkflowName(task.getTaskType());
            Map<String, Object> envelope = buildEnvelope(task);
            // 2) 时序铁律：先落 invocation(INITIATED) + task_run，再发起远程调用（均在事务外，单语句小事务）
            invocation = invocationRecorder.initiate(task, workflowName, envelope);
            run = startRun(task, invocation);
            invocationRecorder.markStreaming(invocation.getPkId());
            // 3) Dify 远程调用（同步 invoke，本线程已是队列消费/异步线程）
            DifyResult result = difyWorkflowClient.runWorkflow(task.getTaskType(), envelope, AuditUsers.currentUserIdMasked());
            long durationMs = System.currentTimeMillis() - startedMillis;
            Map<String, Object> outputs = result.getOutputs() == null ? Map.of() : result.getOutputs();
            Integer tokens = JsonSafe.toInt(firstNonNull(outputs.get("tokensUsed"), outputs.get("tokens")));
            invocationRecorder.markFinished(invocation.getPkId(), result.getTaskId(), tokens, durationMs, null);
            finishRun(run, TaskRunStatus.SUCCEEDED, null, null, durationMs, result.getTaskId());
            updateTaskRunId(taskId, result.getTaskId());
            // 4) 落 AI 草稿（输出一律 AI_DRAFT，raw_response 全量保留）
            AiResearchDraft draft = saveDraft(task, invocation, result, outputs, durationMs);
            if (!casTransition(task, ResearchTaskStatus.RUNNING, ResearchTaskStatus.DRAFT_RECEIVED, null)) {
                // 执行期间被取消/并发修改：草稿与留痕已落库，终止后续升级链
                log.warn("任务执行期间状态被并发修改，终止后续研究链：taskId={}，draftId={}", taskId, draft.getPkId());
                return;
            }
            progressCache.update(taskId, ResearchTaskStatus.DRAFT_RECEIVED.name(), "DRAFT_SAVED", 55, "AI 草稿已接收");
            // 5) 智能体运行留痕（agent_required=1 / 辩论类任务）
            Long agentRunPk = null;
            if (isAgentTask(task)) {
                agentRunPk = agentRunRecorder.recordFromOutputs(task, invocation, result);
            }
            // 6) 六重校验
            if (!casTransition(task, ResearchTaskStatus.DRAFT_RECEIVED, ResearchTaskStatus.VALIDATING, null)) {
                log.warn("任务校验阶段状态被并发修改，终止后续研究链：taskId={}，draftId={}", taskId, draft.getPkId());
                return;
            }
            progressCache.update(taskId, ResearchTaskStatus.VALIDATING.name(), "VALIDATING", 70, "六重校验中");
            DraftValidationResult validation = validationChain.validate(new DraftValidationContext(task, draft, outputs));
            writeValidationResult(draft.getPkId(), validation);
            if (!validation.isPassed()) {
                // 校验未通过：保存原响应与逐项结果，不盲重试、不生成 claim，任务转待人工复核
                if (!casTransition(task, ResearchTaskStatus.VALIDATING, ResearchTaskStatus.NEEDS_REVIEW,
                    w -> w.set(ResearchTask::getErrorCode, validation.getErrorCode())
                        .set(ResearchTask::getFinishedAt, LocalDateTime.now()))) {
                    return;
                }
                progressCache.update(taskId, ResearchTaskStatus.NEEDS_REVIEW.name(), "NEEDS_REVIEW", 100, "校验未通过，待人工复核");
                log.warn("任务草稿校验未通过转待人工复核：taskId={}，errorCode={}，detail={}",
                    taskId, validation.getErrorCode(), validation.getDetail());
                publishCompleted(task, ResearchTaskStatus.NEEDS_REVIEW.name());
                return;
            }
            // 7) 校验通过：草稿升级 READY_FOR_RESEARCH，Spring Boot 生成事实链
            draftMapper.update(null, new LambdaUpdateWrapper<AiResearchDraft>()
                .eq(AiResearchDraft::getPkId, draft.getPkId())
                .set(AiResearchDraft::getValidationStatus, AiDraftValidationStatus.READY_FOR_RESEARCH.name()));
            if (!casTransition(task, ResearchTaskStatus.VALIDATING, ResearchTaskStatus.RESEARCHING, null)) {
                log.warn("任务研究阶段状态被并发修改，终止事实链生成：taskId={}，draftId={}", taskId, draft.getPkId());
                return;
            }
            progressCache.update(taskId, ResearchTaskStatus.RESEARCHING.name(), "FACT_CHAIN", 85, "事实链生成中");
            if (ResearchTaskType.NEWS_BRIEF_GENERATION.name().equals(task.getTaskType())) {
                // 速递生成任务：校验通过草稿 → news_brief 记录（发号+链接真实性校验，详设_2 §1.5-⑰）
                newsBriefService.createFromDraft(task, draft, outputs);
            } else {
                factChainAssembler.assemble(task, draft, outputs, agentRunPk);
            }
            // 8) 完成
            if (!casTransition(task, ResearchTaskStatus.RESEARCHING, ResearchTaskStatus.COMPLETED,
                w -> w.set(ResearchTask::getFinishedAt, LocalDateTime.now()))) {
                return;
            }
            progressCache.update(taskId, ResearchTaskStatus.COMPLETED.name(), "COMPLETED", 100, "研究完成");
            log.info("任务执行完成：taskId={}，taskCode={}，耗时 {}ms，draftId={}",
                taskId, task.getTaskCode(), durationMs, draft.getPkId());
            publishCompleted(task, ResearchTaskStatus.COMPLETED.name());
        } catch (Exception e) {
            handleFailure(task, invocation, run, e, System.currentTimeMillis() - startedMillis);
        }
    }

    /**
     * 失败分类处置：QPF-DIFY-001（配置类）直接 FAILED；超时/中断/未分类在 retry_count &lt; max_retry 内
     * 置 RETRYABLE 并延迟重入队（指数退避），超限置 FAILED。
     */
    private void handleFailure(ResearchTask task, DifyInvocation invocation, ResearchTaskRun run,
                               Exception e, long durationMs) {
        Long taskId = task.getPkId();
        String code = extractErrorCode(e);
        String message = JsonSafe.truncate(StrUtil.blankToDefault(e.getMessage(), e.getClass().getSimpleName()), ERROR_MESSAGE_MAX);
        boolean timeout = "QPF-DIFY-002".equals(code);
        log.error("任务执行失败：taskId={}，taskCode={}，errorCode={}，message={}", taskId, task.getTaskCode(), code, message, e);
        try {
            if (invocation != null && invocation.getPkId() != null) {
                if (timeout) {
                    invocationRecorder.markTimeout(invocation.getPkId(), message);
                } else {
                    invocationRecorder.markError(invocation.getPkId(), code, message);
                }
            }
            finishRun(run, timeout ? TaskRunStatus.TIMEOUT : TaskRunStatus.FAILED, code, message, durationMs, null);
        } catch (Exception ex) {
            log.error("失败留痕写入异常（不影响状态处置）：taskId={}", taskId, ex);
        }

        ResearchTask fresh = taskMapper.selectById(taskId);
        ResearchTaskStatus current = parseStatus(fresh == null ? task.getStatus() : fresh.getStatus());
        if (current == null) {
            log.error("任务状态 [{}] 无法识别，失败处置中止待人工：taskId={}", fresh == null ? null : fresh.getStatus(), taskId);
            return;
        }
        int retryCount = fresh == null || fresh.getRetryCount() == null ? 0 : fresh.getRetryCount();
        int maxRetry = fresh == null || fresh.getMaxRetry() == null ? 0 : fresh.getMaxRetry();
        // QPF-DIFY-001（Workflow 未登记）属配置缺陷，重试无意义，直接 FAILED
        boolean retriable = !"QPF-DIFY-001".equals(code) && retryCount < maxRetry;
        if (retriable && current.canTransitionTo(ResearchTaskStatus.RETRYABLE)) {
            casTransition(task, current, ResearchTaskStatus.RETRYABLE,
                w -> w.set(ResearchTask::getErrorCode, code).set(ResearchTask::getRetryCount, retryCount + 1));
            long delay = (long) researchProperties.getQueue().getRetryBackoffSeconds() * (1L << Math.min(retryCount, 4));
            taskQueue.enqueueWithDelay(taskId, delay);
            progressCache.update(taskId, ResearchTaskStatus.RETRYABLE.name(), "WAIT_RETRY", 30,
                StrUtil.format("执行失败（{}），{} 秒后第 {} 次重试", code, delay, retryCount + 1));
            log.warn("任务置 RETRYABLE 并延迟重入队：taskId={}，errorCode={}，retryCount={}→{}，delaySeconds={}",
                taskId, code, retryCount, retryCount + 1, delay);
        } else if (current.canTransitionTo(ResearchTaskStatus.FAILED)) {
            casTransition(task, current, ResearchTaskStatus.FAILED,
                w -> w.set(ResearchTask::getErrorCode, code).set(ResearchTask::getFinishedAt, LocalDateTime.now()));
            progressCache.update(taskId, ResearchTaskStatus.FAILED.name(), "FAILED", 100, "任务失败（重试超限或不可重试）");
            log.error("任务置 FAILED（retriable={}，retryCount={}，maxRetry={}）：taskId={}，errorCode={}",
                retriable, retryCount, maxRetry, taskId, code);
            publishCompleted(task, ResearchTaskStatus.FAILED.name());
        } else {
            // 执行期间被取消等：保持现状，交由状态机与补偿链处理
            log.warn("任务当前状态 {} 不允许迁移 RETRYABLE/FAILED，保持现状：taskId={}", current, taskId);
        }
    }

    /**
     * 组装 Dify 输入 Envelope（最小必要上下文，详设_2 §1.6；不传交易凭据/无关个人信息）。
     */
    private Map<String, Object> buildEnvelope(ResearchTask task) {
        Map<String, Object> structuredContext = new LinkedHashMap<>(contextProvider.freeze(task));
        structuredContext.put("materialIds", task.getMaterialIds());
        structuredContext.put("subjectRefs", task.getSubjectRefs());
        structuredContext.put("instrumentRefs", task.getInstrumentRefs());
        structuredContext.put("researchQuestion", task.getResearchQuestion());
        structuredContext.put("researchPeriod", task.getResearchPeriod());
        structuredContext.put("entryType", task.getEntryType());
        structuredContext.put("assetType", task.getAssetType());
        structuredContext.put("snapshotId", task.getSnapshotId());
        structuredContext.put("snapshotRefs", task.getSnapshotRefs());
        structuredContext.put("agentRequired", task.getAgentRequired());
        if (isAgentTask(task)) {
            structuredContext.put("maxDebateRounds", researchProperties.getAgent().getMaxDebateRounds());
        }
        if (task.getAsOfTime() != null) {
            structuredContext.put("asOfTime", task.getAsOfTime().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        }

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("requestId", IdUtil.fastSimpleUUID());
        int attempt = (task.getRetryCount() == null ? 0 : task.getRetryCount()) + 1;
        envelope.put("idempotencyKey", StrUtil.blankToDefault(task.getIdempotencyKey(), task.getTaskCode()) + "-r" + attempt);
        envelope.put("researchTaskId", task.getPkId());
        envelope.put("taskType", task.getTaskType());
        envelope.put("schemaVersion", task.getSchemaVersion());
        envelope.put("researchQuestion", task.getResearchQuestion());
        envelope.put("researchPeriod", task.getResearchPeriod());
        if (task.getAsOfTime() != null) {
            envelope.put("asOfTime", task.getAsOfTime().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        }
        envelope.put("structuredContext", structuredContext);
        return envelope;
    }

    /**
     * 新建执行记录（run_no 递增，重试新建不覆盖旧记录，详设文档 §1.5-①）。
     */
    private ResearchTaskRun startRun(ResearchTask task, DifyInvocation invocation) {
        Long count = runMapper.selectCount(new LambdaQueryWrapper<ResearchTaskRun>()
            .eq(ResearchTaskRun::getResearchTaskId, task.getPkId()));
        int runNo = (count == null ? 0 : count.intValue()) + 1;
        ResearchTaskRun previous = runMapper.selectOne(new LambdaQueryWrapper<ResearchTaskRun>()
            .eq(ResearchTaskRun::getResearchTaskId, task.getPkId())
            .orderByDesc(ResearchTaskRun::getRunNo)
            .last("LIMIT 1"));
        ResearchTaskRun run = new ResearchTaskRun();
        run.setPkId(snowflake.nextId());
        run.setResearchTaskId(task.getPkId());
        run.setRunNo(runNo);
        run.setInvocationId(invocation == null ? null : invocation.getPkId());
        run.setStatus(TaskRunStatus.RUNNING.name());
        run.setStartedAt(LocalDateTime.now());
        run.setRetryOfRunId(previous == null ? null : previous.getPkId());
        run.setExecutionRoute(StrUtil.blankToDefault(task.getExecutionRoute(), "DIFY_STANDARD"));
        run.setCreateBy(AuditUsers.currentUserOrNull());
        runMapper.insert(run);
        log.info("任务执行记录已创建：taskId={}，runNo={}，runPkId={}，invocationId={}",
            task.getPkId(), runNo, run.getPkId(), run.getInvocationId());
        return run;
    }

    private void finishRun(ResearchTaskRun run, TaskRunStatus status, String errorCode,
                           String errorMessage, long durationMs, String difyRunId) {
        if (run == null || run.getPkId() == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        runMapper.update(null, new LambdaUpdateWrapper<ResearchTaskRun>()
            .eq(ResearchTaskRun::getPkId, run.getPkId())
            .set(ResearchTaskRun::getStatus, status.name())
            .set(ResearchTaskRun::getFinishedAt, now)
            .set(ResearchTaskRun::getDurationMs, durationMs)
            .set(errorCode != null, ResearchTaskRun::getErrorCode, errorCode)
            .set(errorMessage != null, ResearchTaskRun::getErrorMessage, errorMessage)
            .set(StrUtil.isNotBlank(difyRunId), ResearchTaskRun::getRunId, difyRunId)
            .set(ResearchTaskRun::getUpdateBy, AuditUsers.currentUserOrNull()));
    }

    /**
     * 落 AI 草稿（结构化列 + raw_response 全量保留，详设_2 §9.4；一切取值判空，外部输出不可信）。
     */
    private AiResearchDraft saveDraft(ResearchTask task, DifyInvocation invocation, DifyResult result,
                                      Map<String, Object> outputs, long durationMs) {
        AiResearchDraft draft = new AiResearchDraft();
        draft.setPkId(snowflake.nextId());
        draft.setResearchTaskId(task.getPkId());
        draft.setDraftKind(draftKindOf(task.getTaskType()));
        draft.setRunId(result.getTaskId());
        draft.setInvocationId(invocation == null ? null : invocation.getPkId());
        draft.setAgentRunId(JsonSafe.str(outputs.get("agentRunId")));
        draft.setModelVersion(JsonSafe.str(outputs.get("modelVersion")));
        draft.setWorkflowVersion(task.getWorkflowVersion());
        draft.setPromptVersion(task.getPromptVersion());
        draft.setSchemaVersion(task.getSchemaVersion());
        draft.setModelName(JsonSafe.str(firstNonNull(outputs.get("modelName"), outputs.get("model"))));
        draft.setTokensUsed(JsonSafe.toInt(firstNonNull(outputs.get("tokensUsed"), outputs.get("tokens"))));
        draft.setDurationMs(durationMs);
        draft.setFinishedAt(LocalDateTime.now());
        draft.setSummary(JsonSafe.str(outputs.get("summary")));
        draft.setFactCandidates(JsonSafe.toJson(outputs.get("factCandidates")));
        draft.setImpactScopeCandidate(JsonSafe.truncate(
            JsonSafe.str(firstNonNull(outputs.get("impactScope"), outputs.get("impactScopeCandidate"))), 255));
        draft.setImpactLevelCandidate(JsonSafe.truncate(
            JsonSafe.str(firstNonNull(outputs.get("impactLevel"), outputs.get("impactLevelCandidate"))), 255));
        draft.setDirectionCandidate(JsonSafe.truncate(
            JsonSafe.str(firstNonNull(outputs.get("direction"), outputs.get("directionCandidate"))), 255));
        draft.setSubjectCandidates(JsonSafe.toJson(outputs.get("subjectCandidates")));
        draft.setCitations(JsonSafe.toJson(outputs.get("citations")));
        draft.setCounterQuestions(JsonSafe.toJson(outputs.get("counterQuestions")));
        draft.setPredictionDraft(JsonSafe.toJson(outputs.get("predictionDraft")));
        draft.setFollowUpDataRequired(JsonSafe.toJson(outputs.get("followUpDataRequired")));
        draft.setWarnings(JsonSafe.truncate(JsonSafe.toJson(outputs.get("warnings")), 1000));
        // raw_response 全量保留（关联链断环时输出永久停留 AI_DRAFT，详设0 §5.11）
        draft.setRawResponse(JSONUtil.toJsonStr(outputs));
        draft.setValidationStatus(AiDraftValidationStatus.PENDING.name());
        draft.setReviewStatus(DraftReviewStatus.NONE.name());
        draft.setCreateBy(AuditUsers.currentUserOrNull());
        draftMapper.insert(draft);
        log.info("AI 草稿已落库（AI_DRAFT）：draftId={}，taskId={}，draftKind={}，invocationId={}",
            draft.getPkId(), task.getPkId(), draft.getDraftKind(), draft.getInvocationId());
        return draft;
    }

    /**
     * 校验逐项结果 + 错误码写回草稿（六项逐项结果 JSON，短路项 SKIPPED）。
     */
    private void writeValidationResult(Long draftId, DraftValidationResult validation) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (DraftValidationResult.Item item : validation.itemViews()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("validator", item.validator());
            row.put("order", item.order());
            row.put("state", item.state());
            row.put("detail", item.detail());
            items.add(row);
        }
        String failedStatus = validation.isPassed() ? null : validation.getErrorCode();
        draftMapper.update(null, new LambdaUpdateWrapper<AiResearchDraft>()
            .eq(AiResearchDraft::getPkId, draftId)
            .set(AiResearchDraft::getValidationResult, JSONUtil.toJsonStr(items))
            .set(failedStatus != null, AiResearchDraft::getValidationErrorCode, failedStatus)
            // 失败时同步置草稿校验状态（错误码与 AiDraftValidationStatus 枚举名一致）
            .set(failedStatus != null, AiResearchDraft::getValidationStatus, failedStatus)
            .set(AiResearchDraft::getUpdateBy, AuditUsers.currentUserOrNull()));
        log.info("草稿校验结果已写回：draftId={}，passed={}，errorCode={}，detail={}",
            draftId, validation.isPassed(), validation.getErrorCode(), validation.getDetail());
    }

    /**
     * CAS 状态迁移：转移表校验 + 条件更新（WHERE status=from），未生效说明并发已改，返回 false。
     */
    private boolean casTransition(ResearchTask task, ResearchTaskStatus from, ResearchTaskStatus to,
                                  Consumer<LambdaUpdateWrapper<ResearchTask>> extra) {
        if (!from.canTransitionTo(to)) {
            log.error("任务状态非法迁移被转移表拦截（QPF-RESEARCH-003）：taskId={}，{} → {}", task.getPkId(), from, to);
            return false;
        }
        LambdaUpdateWrapper<ResearchTask> wrapper = new LambdaUpdateWrapper<ResearchTask>()
            .eq(ResearchTask::getPkId, task.getPkId())
            .eq(ResearchTask::getStatus, from.name())
            .set(ResearchTask::getStatus, to.name())
            .set(ResearchTask::getUpdateBy, AuditUsers.currentUserOrNull());
        if (extra != null) {
            extra.accept(wrapper);
        }
        int updated = taskMapper.update(null, wrapper);
        if (updated == 0) {
            log.warn("任务状态迁移未生效（并发已修改，幂等跳过）：taskId={}，{} → {}", task.getPkId(), from, to);
            return false;
        }
        task.setStatus(to.name());
        log.info("任务状态迁移：taskId={}，taskCode={}，{} → {}", task.getPkId(), task.getTaskCode(), from, to);
        return true;
    }

    private void updateTaskRunId(Long taskId, String runId) {
        if (StrUtil.isBlank(runId)) {
            return;
        }
        taskMapper.update(null, new LambdaUpdateWrapper<ResearchTask>()
            .eq(ResearchTask::getPkId, taskId)
            .set(ResearchTask::getRunId, runId));
    }

    private void publishCompleted(ResearchTask task, String finalStatus) {
        try {
            eventPublisher.publishEvent(new ResearchTaskCompletedEvent(task.getPkId(), task.getTaskCode(), finalStatus));
            log.info("研究任务完成事件已发布：taskId={}，taskCode={}，status={}", task.getPkId(), task.getTaskCode(), finalStatus);
        } catch (Exception e) {
            // 事件发布失败不影响任务终态（通知属旁路）
            log.error("研究任务完成事件发布失败（不影响终态）：taskId={}", task.getPkId(), e);
        }
    }

    /**
     * draft_kind 按任务类型路由：辩论→TA_DEBATE，风险辩论→TA_RISK，速递→BRIEF，其余→DIFY。
     */
    private String draftKindOf(String taskType) {
        if (ResearchTaskType.TRADING_AGENTS_DEBATE.name().equals(taskType)) {
            return DraftKind.TA_DEBATE.name();
        }
        if (ResearchTaskType.RISK_DEBATE.name().equals(taskType)) {
            return DraftKind.TA_RISK.name();
        }
        if (ResearchTaskType.NEWS_BRIEF_GENERATION.name().equals(taskType)) {
            return DraftKind.BRIEF.name();
        }
        return DraftKind.DIFY.name();
    }

    private boolean isAgentTask(ResearchTask task) {
        return Integer.valueOf(1).equals(task.getAgentRequired())
            || ResearchTaskType.TRADING_AGENTS_DEBATE.name().equals(task.getTaskType())
            || ResearchTaskType.RISK_DEBATE.name().equals(task.getTaskType());
    }

    private String extractErrorCode(Exception e) {
        if (e instanceof ServiceException && e.getMessage() != null) {
            Matcher matcher = ERROR_CODE.matcher(e.getMessage());
            if (matcher.find()) {
                return matcher.group(1);
            }
        }
        return FALLBACK_ERROR_CODE;
    }

    private ResearchTaskStatus parseStatus(String raw) {
        if (StrUtil.isBlank(raw)) {
            return null;
        }
        for (ResearchTaskStatus status : ResearchTaskStatus.values()) {
            if (status.name().equals(raw)) {
                return status;
            }
        }
        return null;
    }

    private Object firstNonNull(Object a, Object b) {
        return a != null ? a : b;
    }
}
