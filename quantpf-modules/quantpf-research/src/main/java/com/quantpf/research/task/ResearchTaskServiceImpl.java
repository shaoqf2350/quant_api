package com.quantpf.research.task;

import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.quantpf.domain.bo.ResearchTaskBo;
import com.quantpf.domain.entity.AgentRun;
import com.quantpf.domain.entity.DataRawSnapshot;
import com.quantpf.domain.entity.DifyInvocation;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.entity.ResearchTaskRun;
import com.quantpf.domain.enums.AgentResearchMode;
import com.quantpf.domain.enums.AgentRunStatus;
import com.quantpf.domain.enums.CandidateEntryType;
import com.quantpf.domain.enums.ExecutionRoute;
import com.quantpf.domain.enums.InvocationStatus;
import com.quantpf.domain.enums.NotifyChannel;
import com.quantpf.domain.enums.ResearchAssetType;
import com.quantpf.domain.enums.ResearchPeriod;
import com.quantpf.domain.enums.ResearchTaskStatus;
import com.quantpf.domain.enums.ResearchTaskType;
import com.quantpf.domain.enums.TaskNotifyStatus;
import com.quantpf.domain.enums.TaskRunStatus;
import com.quantpf.domain.persistence.mapper.AgentRunMapper;
import com.quantpf.domain.persistence.mapper.DataRawSnapshotMapper;
import com.quantpf.domain.persistence.mapper.DifyInvocationMapper;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.ResearchTaskMapper;
import com.quantpf.domain.persistence.mapper.ResearchTaskRunMapper;
import com.quantpf.domain.vo.AgentRunVo;
import com.quantpf.domain.vo.DifyInvocationVo;
import com.quantpf.domain.vo.ResearchTaskRunVo;
import com.quantpf.domain.vo.ResearchTaskVo;
import com.quantpf.domain.vo.TaskTimelineVo;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.redis.utils.RedisUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 研究任务服务实现（《详设_2 代码落地指导文档》§2.3 ResearchTaskAppService / §2.7-1~3）。
 *
 * <p>创建：引导式 Bo → 8 项前置检查 v1 务实版（枚举合法性、幂等键、材料存在性可查则查、
 * 标的身份解析、快照引用记录冻结），不足置 WAITING_FOR_INPUT（界面普通语言说明缺失项，不得标记完成）；
 * 通过后 CREATED→CONTEXT_PREPARED→QUEUED 并入 Redis Stream 队列。</p>
 *
 * <p>取消/重试：一律经枚举转移表 canTransitionTo 校验（表驱动状态机，非法迁移抛 QPF-RESEARCH-003）；
 * 重试校验 retry_count &lt; max_retry，执行时新建 run_no 不覆盖旧记录。</p>
 *
 * <p>事务纪律：写库均为单语句小事务（自动提交），Redis/队列等外部 IO 不在事务内。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResearchTaskServiceImpl implements IResearchTaskService {

    /** 任务创建幂等键前缀（详设文档 §1.7：idem:task:{idempotencyKey}，SETNX TTL 24h） */
    private static final String IDEM_KEY_PREFIX = "quant:research:idem:task:";

    /** 幂等键 TTL */
    private static final Duration IDEM_TTL = Duration.ofHours(24);

    /** IN 分批大小（硬性要求：IN 超 600 条分批） */
    private static final int BATCH_SIZE = 600;

    private final ResearchTaskMapper taskMapper;
    private final ResearchTaskRunMapper runMapper;
    private final DifyInvocationMapper invocationMapper;
    private final AgentRunMapper agentRunMapper;
    private final DataRawSnapshotMapper snapshotMapper;
    private final InstrumentMapper instrumentMapper;
    private final ResearchTaskFactory taskFactory;
    private final ResearchTaskQueue taskQueue;
    private final com.quantpf.research.context.ResearchContextProvider contextProvider;
    private final com.quantpf.research.seminar.SeminarExecutionOwnership seminarOwnership;

    private void requireStandalone(Long taskId) {
        if (taskId != null && seminarOwnership.bound(taskId)) throw new ServiceException("该技术任务由智能体研讨会管理");
    }

    @Override
    public Long createTask(ResearchTaskBo bo) {
        return createTask(bo, false);
    }

    @Override
    public Long createTask(ResearchTaskBo bo, boolean agentRequired) {
        if (bo == null) { throw new ServiceException("研究输入不能为空"); }
        ResearchTaskPolicy.requireExecutable(bo.getTaskType());
        // 1) 枚举合法性（客户端错误直接拒绝，普通语言说明）
        validateEnums(bo);
        // 2) 幂等检查（Redis SETNX 快路径 + DB 唯一键兜底；同键不同参抛 QPF-IDEMP-001）
        Long existingId = checkIdempotency(bo);
        if (existingId != null) {
            return existingId;
        }
        // 3) 工厂组装（雪花 pkId/taskCode、as_of_time 点时冻结、快照引用记录、默认值、审计字段）
        ResearchTask task = taskFactory.create(bo, agentRequired);
        // 4) 前置检查（材料存在性可查则查、标的身份解析）：不足置 WAITING_FOR_INPUT，不得标记完成
        List<String> missing = runPreChecks(task);
        if (!missing.isEmpty()) {
            task.setStatus(ResearchTaskStatus.WAITING_FOR_INPUT.name());
            task.setRemark(JsonSafe.truncate("前置检查未通过，等待补充输入：" + String.join("；", missing), 500));
            Long taskId = insertTask(task);
            if (!java.util.Objects.equals(taskId, task.getPkId())) {
                return sameRequest(requireTask(taskId), bo);
            }
            log.warn("研究任务前置检查未通过置 WAITING_FOR_INPUT：taskId={}，taskCode={}，缺失项={}",
                taskId, task.getTaskCode(), missing);
            return taskId;
        }
        Long taskId = insertTask(task);
        if (!java.util.Objects.equals(taskId, task.getPkId())) {
            return sameRequest(requireTask(taskId), bo);
        }
        contextProvider.freeze(task);
        log.info("研究任务创建成功：taskId={}，taskCode={}，taskType={}，agentRequired={}，asOfTime={}，snapshotRefs={}",
            taskId, task.getTaskCode(), task.getTaskType(), task.getAgentRequired(), task.getAsOfTime(), task.getSnapshotRefs());
        // 5) CREATED→CONTEXT_PREPARED→QUEUED + 入队（队列内部含 Redis 降级直接异步执行）
        transition(task, ResearchTaskStatus.CREATED, ResearchTaskStatus.CONTEXT_PREPARED, null);
        transition(task, ResearchTaskStatus.CONTEXT_PREPARED, ResearchTaskStatus.QUEUED,
            w -> w.set(ResearchTask::getQueuedAt, LocalDateTime.now()));
        taskQueue.enqueue(taskId);
        return taskId;
    }

    @Override
    public void submitTask(Long pkId) {
        requireStandalone(pkId);
        ResearchTask task = requireTask(pkId);
        ResearchTaskPolicy.requireExecutable(task.getTaskType());
        ResearchTaskStatus status = parseStatus(task.getStatus());
        if (status == ResearchTaskStatus.QUEUED || status == ResearchTaskStatus.RUNNING
            || status == ResearchTaskStatus.COMPLETED) {
            return;
        }
        if (status != ResearchTaskStatus.CREATED && status != ResearchTaskStatus.CONTEXT_PREPARED) {
            throw new ServiceException("当前任务不能提交，请补充输入或使用允许的重试操作（QPF-RESEARCH-003）");
        }
        List<String> missing = runPreChecks(task);
        if (!missing.isEmpty()) {
            throw new ServiceException("研究输入未就绪：" + String.join("；", missing));
        }
        contextProvider.freeze(task);
        if (status == ResearchTaskStatus.CREATED) {
            transition(task, status, ResearchTaskStatus.CONTEXT_PREPARED, null);
        }
        transition(task, ResearchTaskStatus.CONTEXT_PREPARED, ResearchTaskStatus.QUEUED,
            w -> w.set(ResearchTask::getQueuedAt, LocalDateTime.now()));
        taskQueue.enqueue(pkId);
    }

    @Override
    public void cancelTask(Long pkId, String reason) {
        requireStandalone(pkId);
        ResearchTask task = requireTask(pkId);
        ResearchTaskStatus current = parseStatus(task.getStatus());
        if (current == null) {
            throw new ServiceException(StrUtil.format("任务状态 [{}] 无法识别，不允许取消（QPF-RESEARCH-003）", task.getStatus()));
        }
        if (!current.canTransitionTo(ResearchTaskStatus.CANCELLED)) {
            throw new ServiceException(StrUtil.format(
                "当前状态【{}】不允许取消（QPF-RESEARCH-003）：已完成/已失败/已取消的任务不可再取消", current.getDesc()));
        }
        int updated = taskMapper.update(null, new LambdaUpdateWrapper<ResearchTask>()
            .eq(ResearchTask::getPkId, pkId)
            .eq(ResearchTask::getStatus, current.name())
            .set(ResearchTask::getStatus, ResearchTaskStatus.CANCELLED.name())
            .set(ResearchTask::getCancelReason, JsonSafe.truncate(reason, 255))
            .set(ResearchTask::getFinishedAt, LocalDateTime.now())
            .set(ResearchTask::getUpdateBy, AuditUsers.currentUserOrNull()));
        if (updated == 0) {
            throw new ServiceException("任务状态已被并发修改，请刷新后重试（QPF-RESEARCH-003）");
        }
        // 未终结的执行记录联动置 CANCELLED
        runMapper.update(null, new LambdaUpdateWrapper<ResearchTaskRun>()
            .eq(ResearchTaskRun::getResearchTaskId, pkId)
            .in(ResearchTaskRun::getStatus, TaskRunStatus.QUEUED.name(), TaskRunStatus.RUNNING.name())
            .set(ResearchTaskRun::getStatus, TaskRunStatus.CANCELLED.name())
            .set(ResearchTaskRun::getFinishedAt, LocalDateTime.now())
            .set(ResearchTaskRun::getUpdateBy, AuditUsers.currentUserOrNull()));
        log.info("研究任务已取消：taskId={}，taskCode={}，原状态={}，reason={}", pkId, task.getTaskCode(), current, reason);
    }

    @Override
    public void retryTask(Long pkId) {
        requireStandalone(pkId);
        ResearchTask task = requireTask(pkId);
        ResearchTaskPolicy.requireExecutable(task.getTaskType());
        ResearchTaskStatus current = parseStatus(task.getStatus());
        if (current != ResearchTaskStatus.RETRYABLE && current != ResearchTaskStatus.FAILED) {
            throw new ServiceException(StrUtil.format(
                "仅可重试（RETRYABLE）或失败（FAILED）任务允许重试（QPF-RESEARCH-003），当前状态【{}】",
                current == null ? task.getStatus() : current.getDesc()));
        }
        int retryCount = task.getRetryCount() == null ? 0 : task.getRetryCount();
        int maxRetry = task.getMaxRetry() == null ? 0 : task.getMaxRetry();
        if (retryCount >= maxRetry) {
            throw new ServiceException(StrUtil.format(
                "已达有界重试上限（retry_count={}，max_retry={}），不再自动重试，请人工处理（QPF-RESEARCH-003）",
                retryCount, maxRetry));
        }
        if (!current.canTransitionTo(ResearchTaskStatus.QUEUED)) {
            // FAILED 为状态机终态（详设_2 §19.2 转移表），不允许重新入队
            throw new ServiceException(StrUtil.format(
                "任务已处于终态【{}】，状态机不允许重试（QPF-RESEARCH-003）", current.getDesc()));
        }
        int updated = taskMapper.update(null, new LambdaUpdateWrapper<ResearchTask>()
            .eq(ResearchTask::getPkId, pkId)
            .eq(ResearchTask::getStatus, current.name())
            .set(ResearchTask::getStatus, ResearchTaskStatus.QUEUED.name())
            .set(ResearchTask::getRetryCount, retryCount + 1)
            .set(ResearchTask::getQueuedAt, LocalDateTime.now())
            .set(ResearchTask::getStartedAt, null)
            .set(ResearchTask::getFinishedAt, null)
            .set(ResearchTask::getErrorCode, null)
            .set(ResearchTask::getUpdateBy, AuditUsers.currentUserOrNull()));
        if (updated == 0) {
            throw new ServiceException("任务状态已被并发修改，请刷新后重试（QPF-RESEARCH-003）");
        }
        taskQueue.enqueue(pkId);
        // 重试执行时由 ResearchTaskExecutor 新建 run_no（run_no 递增，不覆盖旧记录）
        log.info("研究任务手动重试已受理：taskId={}，taskCode={}，retryCount={}→{}，已重新入队",
            pkId, task.getTaskCode(), retryCount, retryCount + 1);
    }

    @Override
    public ResearchTaskVo queryTaskById(Long pkId) {
        requireStandalone(pkId);
        ResearchTaskVo vo = taskMapper.selectVoById(pkId);
        if (vo != null) {
            fillTaskTexts(vo);
        }
        return vo;
    }

    @Override
    public PageResult<ResearchTaskVo> queryTaskPage(String status, String taskType, String researchPeriod, PageQuery pageQuery) {
        LambdaQueryWrapper<ResearchTask> wrapper = new LambdaQueryWrapper<ResearchTask>()
            .eq(StrUtil.isNotBlank(status), ResearchTask::getStatus, status)
            .eq(StrUtil.isNotBlank(taskType), ResearchTask::getTaskType, taskType)
            .eq(StrUtil.isNotBlank(researchPeriod), ResearchTask::getResearchPeriod, researchPeriod)
            .apply(com.quantpf.research.seminar.SeminarExecutionOwnership.NOT_SEMINAR)
            .orderByDesc(ResearchTask::getCreateTime);
        Page<ResearchTaskVo> page = taskMapper.selectVoPage(pageQuery.build(), wrapper);
        List<ResearchTaskVo> rows = page.getRecords();
        if (rows != null) {
            rows.forEach(this::fillTaskTexts);
        }
        return PageResult.build(rows, page.getTotal());
    }

    @Override
    public TaskTimelineVo queryTimeline(Long pkId) {
        requireStandalone(pkId);
        ResearchTaskVo task = taskMapper.selectVoById(pkId);
        if (task == null) {
            throw new ServiceException("研究任务不存在（QPF-RESEARCH-TASK-001）");
        }
        fillTaskTexts(task);
        TaskTimelineVo timeline = new TaskTimelineVo();
        timeline.setTask(task);
        // 历次执行/重试记录（run_no 升序；单查询防 N+1）
        List<ResearchTaskRunVo> runs = runMapper.selectVoList(new LambdaQueryWrapper<ResearchTaskRun>()
            .eq(ResearchTaskRun::getResearchTaskId, pkId)
            .orderByAsc(ResearchTaskRun::getRunNo));
        if (runs != null) {
            runs.forEach(run -> {
                run.setStatusText(TaskRunStatus.descOf(run.getStatus()));
                run.setExecutionRouteText(ExecutionRoute.descOf(run.getExecutionRoute()));
            });
        }
        timeline.setRuns(runs);
        // 最近一次 Dify 调用留痕（未调用为 null）
        List<DifyInvocationVo> invocations = invocationMapper.selectVoList(new LambdaQueryWrapper<DifyInvocation>()
            .eq(DifyInvocation::getResearchTaskId, pkId)
            .orderByDesc(DifyInvocation::getCreateTime)
            .last("LIMIT 1"));
        if (invocations != null && !invocations.isEmpty()) {
            DifyInvocationVo invocation = invocations.get(0);
            invocation.setStatusText(InvocationStatus.descOf(invocation.getStatus()));
            invocation.setTaskTypeText(ResearchTaskType.descOf(invocation.getTaskType()));
            timeline.setInvocation(invocation);
        }
        // 智能体运行记录（agent_required=1 时存在）
        if (Integer.valueOf(1).equals(task.getAgentRequired())) {
            List<AgentRunVo> agentRuns = agentRunMapper.selectVoList(new LambdaQueryWrapper<AgentRun>()
                .eq(AgentRun::getResearchTaskId, pkId)
                .orderByDesc(AgentRun::getCreateTime)
                .last("LIMIT 1"));
            if (agentRuns != null && !agentRuns.isEmpty()) {
                AgentRunVo agentRun = agentRuns.get(0);
                agentRun.setResearchModeText(AgentResearchMode.descOf(agentRun.getResearchMode()));
                agentRun.setStatusText(AgentRunStatus.descOf(agentRun.getStatus()));
                timeline.setAgentRun(agentRun);
            }
        }
        return timeline;
    }

    // ==================== 私有方法 ====================

    /**
     * 枚举合法性校验（非法值属客户端错误，普通语言拒绝）。
     */
    private void validateEnums(ResearchTaskBo bo) {
        if (parseEnum(ResearchTaskType.class, bo.getTaskType()) == null) {
            throw new ServiceException(StrUtil.format("任务类型 [{}] 非法（QPF-RESEARCH-001），请从下拉字典选择", bo.getTaskType()));
        }
        if (StrUtil.isNotBlank(bo.getResearchPeriod()) && parseEnum(ResearchPeriod.class, bo.getResearchPeriod()) == null) {
            throw new ServiceException(StrUtil.format("研究周期 [{}] 非法（QPF-RESEARCH-001），须为 SHORT/MEDIUM/LONG", bo.getResearchPeriod()));
        }
        if (StrUtil.isNotBlank(bo.getEntryType()) && parseEnum(CandidateEntryType.class, bo.getEntryType()) == null) {
            throw new ServiceException(StrUtil.format("候选入口 [{}] 非法（QPF-RESEARCH-001），请从下拉字典选择", bo.getEntryType()));
        }
        if (StrUtil.isNotBlank(bo.getAssetType()) && parseEnum(ResearchAssetType.class, bo.getAssetType()) == null) {
            throw new ServiceException(StrUtil.format("资产类型 [{}] 非法（QPF-RESEARCH-001），须为 STOCK/FUTURES/SPOT", bo.getAssetType()));
        }
        if (StrUtil.isNotBlank(bo.getNotifyChannels())) {
            for (String channel : bo.getNotifyChannels().split(",")) {
                if (StrUtil.isBlank(channel)) {
                    continue;
                }
                if (parseEnum(NotifyChannel.class, channel.trim()) == null) {
                    throw new ServiceException(StrUtil.format("通知渠道 [{}] 非法（QPF-RESEARCH-001），须为 SSE/EMAIL", channel));
                }
            }
        }
    }

    /**
     * 幂等检查（详设文档 §1.7 / §2.7-1/2）：同键同参返回既有 taskId；同键不同参抛 QPF-IDEMP-001。
     * Redis 异常降级为 DB 唯一键幂等（log.warn，不阻断创建）。
     *
     * @return 既有任务主键；无命中返回 null（继续创建）
     */
    private Long checkIdempotency(ResearchTaskBo bo) {
        String idemKey = bo.getIdempotencyKey();
        if (StrUtil.isBlank(idemKey)) {
            return null;
        }
        String paramsHash = paramsHash(bo);
        ResearchTask stored = selectByIdempotencyKey(idemKey);
        if (stored != null) { return sameRequest(stored, bo); }
        try {
            String redisKey = IDEM_KEY_PREFIX + idemKey;
            boolean first = RedisUtils.setObjectIfAbsent(redisKey, paramsHash, IDEM_TTL);
            if (!first) {
                Object cached = RedisUtils.getCacheObject(redisKey);
                if (cached != null && !paramsHash.equals(String.valueOf(cached))) {
                    throw new ServiceException(StrUtil.format(
                        "相同幂等键 [{}] 提交了不同参数（QPF-IDEMP-001），请更换幂等键或保持参数一致", idemKey));
                }
                ResearchTask exist = selectByIdempotencyKey(idemKey);
                if (exist != null) {
                    log.info("研究任务幂等命中（Redis 快路径），返回原任务：idempotencyKey={}，taskId={}", idemKey, exist.getPkId());
                    return sameRequest(exist, bo);
                }
                // SETNX 残留但 DB 无任务（上次创建失败）：继续创建
            }
        } catch (ServiceException e) {
            throw e;
        } catch (Exception e) {
            log.warn("幂等 Redis 检查失败，降级为 DB 唯一键幂等：idempotencyKey={}，err={}", idemKey, e.getMessage());
            ResearchTask exist = selectByIdempotencyKey(idemKey);
            if (exist != null) {
                log.info("研究任务幂等命中（DB 降级路径），返回原任务：idempotencyKey={}，taskId={}", idemKey, exist.getPkId());
                return sameRequest(exist, bo);
            }
        }
        return null;
    }

    /**
     * 前置检查（8 项 v1 务实版之材料/身份项）：材料存在性可查则查、标的身份可解析则解析。
     *
     * @return 缺失项普通语言清单（空=全部通过）
     */
    private List<String> runPreChecks(ResearchTask task) {
        List<String> missing = new ArrayList<>();
        try { contextProvider.assemble(task); }
        catch (ServiceException e) { missing.add(e.getMessage()); }
        // 材料存在性（模块一 quantpf_data_raw_snapshot：数字按 pk_id，其余按 snapshot_id/external_id）
        List<String> materialRefs = splitCsv(task.getMaterialIds());
        if (!materialRefs.isEmpty()) {
            Set<String> resolved = resolveMaterials(materialRefs);
            List<String> unresolved = materialRefs.stream().filter(ref -> !resolved.contains(ref)).toList();
            if (!unresolved.isEmpty()) {
                missing.add("研究材料不存在或已删除：" + String.join("、", unresolved));
            }
        }
        // 标的身份解析（模块一 quantpf_instrument：数字按 pk_id，其余按 instrument_code）
        List<String> instrumentRefs = splitCsv(task.getInstrumentRefs());
        if (!instrumentRefs.isEmpty()) {
            Set<String> resolved = resolveInstruments(instrumentRefs);
            List<String> unresolved = instrumentRefs.stream().filter(ref -> !resolved.contains(ref)).toList();
            if (!unresolved.isEmpty()) {
                missing.add("标的/合约身份无法解析：" + String.join("、", unresolved));
            }
        }
        // 快照引用：v1 仅记录冻结（工厂已写入 snapshot_id/snapshot_refs/as_of_time），存在性不阻断
        if (task.getSnapshotId() != null && snapshotMapper.selectById(task.getSnapshotId()) == null) {
            log.debug("任务快照引用 {} 未解析到材料记录，v1 仅记录不阻断，taskCode={}", task.getSnapshotId(), task.getTaskCode());
        }
        return missing;
    }

    /**
     * 材料批量解析（分批 IN，防大查询）。
     */
    private Set<String> resolveMaterials(List<String> refs) {
        Set<String> resolved = new LinkedHashSet<>();
        List<Long> ids = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        for (String ref : refs) {
            Long asId = JsonSafe.toLong(ref);
            if (asId != null) {
                ids.add(asId);
            } else {
                codes.add(ref);
            }
        }
        for (List<Long> batch : partition(ids, BATCH_SIZE)) {
            List<DataRawSnapshot> found = snapshotMapper.selectBatchIds(batch);
            if (found != null) {
                found.stream().filter(s -> s != null && s.getPkId() != null)
                    .forEach(s -> resolved.add(String.valueOf(s.getPkId())));
            }
        }
        for (List<String> batch : partition(codes, BATCH_SIZE)) {
            List<DataRawSnapshot> found = snapshotMapper.selectList(new LambdaQueryWrapper<DataRawSnapshot>()
                .in(DataRawSnapshot::getSnapshotId, batch)
                .or()
                .in(DataRawSnapshot::getExternalId, batch));
            if (found != null) {
                found.stream().filter(s -> s != null && s.getSnapshotId() != null)
                    .forEach(s -> resolved.add(s.getSnapshotId()));
                found.stream().filter(s -> s != null && s.getExternalId() != null)
                    .forEach(s -> resolved.add(s.getExternalId()));
            }
        }
        return resolved;
    }

    /**
     * 标的批量解析（分批 IN）。
     */
    private Set<String> resolveInstruments(List<String> refs) {
        Set<String> resolved = new LinkedHashSet<>();
        List<Long> ids = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        for (String ref : refs) {
            Long asId = JsonSafe.toLong(ref);
            if (asId != null) {
                ids.add(asId);
            } else {
                codes.add(ref);
            }
        }
        for (List<Long> batch : partition(ids, BATCH_SIZE)) {
            List<InstrumentEntity> found = instrumentMapper.selectBatchIds(batch);
            if (found != null) {
                found.stream().filter(i -> i != null && i.getId() != null)
                    .forEach(i -> resolved.add(String.valueOf(i.getId())));
            }
        }
        for (List<String> batch : partition(codes, BATCH_SIZE)) {
            List<InstrumentEntity> found = instrumentMapper.selectList(
                new LambdaQueryWrapper<InstrumentEntity>().in(InstrumentEntity::getInstrumentCode, batch));
            if (found != null) {
                found.stream().filter(i -> i != null && i.getInstrumentCode() != null)
                    .forEach(i -> resolved.add(i.getInstrumentCode()));
            }
        }
        return resolved;
    }

    /**
     * 落库（幂等键唯一约束兜底：并发重复提交查回原任务，风格对齐既有 ResearchServiceImpl）。
     */
    private Long insertTask(ResearchTask task) {
        try {
            taskMapper.insert(task);
            return task.getPkId();
        } catch (DuplicateKeyException e) {
            ResearchTask exist = selectByIdempotencyKey(task.getIdempotencyKey());
            if (exist != null) {
                log.info("研究任务幂等命中（唯一键兜底），返回原任务：taskCode={}", exist.getTaskCode());
                return exist.getPkId();
            }
            throw new ServiceException("研究任务创建冲突（QPF-IDEMP-001）：幂等键已被占用");
        }
    }

    /**
     * 状态迁移（转移表校验 + CAS 条件更新；创建链路内部使用，失败抛异常回滚创建流程语义）。
     */
    private void transition(ResearchTask task, ResearchTaskStatus from, ResearchTaskStatus to,
                            java.util.function.Consumer<LambdaUpdateWrapper<ResearchTask>> extra) {
        if (!from.canTransitionTo(to)) {
            throw new ServiceException(StrUtil.format("任务状态非法迁移（QPF-RESEARCH-003）：{} → {}", from, to));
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
            throw new ServiceException(StrUtil.format("任务状态迁移失败（并发修改，{} → {}），请刷新重试（QPF-RESEARCH-003）", from, to));
        }
        task.setStatus(to.name());
    }

    private ResearchTask requireTask(Long pkId) {
        ResearchTask task = pkId == null ? null : taskMapper.selectById(pkId);
        if (task == null) {
            throw new ServiceException("研究任务不存在（QPF-RESEARCH-TASK-001）");
        }
        return task;
    }

    private ResearchTask selectByIdempotencyKey(String idempotencyKey) {
        if (StrUtil.isBlank(idempotencyKey)) {
            return null;
        }
        return taskMapper.selectOne(new LambdaQueryWrapper<ResearchTask>()
            .eq(ResearchTask::getIdempotencyKey, idempotencyKey)
            .last("LIMIT 1"));
    }

    /**
     * 创建参数指纹（同键不同参判定依据）：核心业务字段规范化后 SHA-256。
     */
    private String paramsHash(ResearchTaskBo bo) {
        String canonical = String.join("|",
            StrUtil.nullToEmpty(bo.getTaskType()),
            StrUtil.nullToEmpty(bo.getResearchQuestion()),
            StrUtil.nullToEmpty(bo.getResearchPeriod()),
            StrUtil.nullToEmpty(bo.getMaterialIds()),
            StrUtil.nullToEmpty(bo.getInstrumentRefs()),
            StrUtil.nullToEmpty(bo.getSubjectRefs()),
            StrUtil.nullToEmpty(bo.getEntryType()),
            StrUtil.nullToDefault(bo.getAssetType(), switch (StrUtil.nullToEmpty(bo.getTaskType())) {
                case "STOCK_FUNDAMENTAL_RESEARCH" -> "STOCK";
                case "COMMODITY_SUPPLY_DEMAND" -> "FUTURES";
                case "SPOT_BASIS_TERM_STRUCTURE" -> "SPOT";
                default -> "";
            }));
        return DigestUtil.sha256Hex(canonical);
    }

    private Long sameRequest(ResearchTask stored, ResearchTaskBo bo) {
        ResearchTaskBo original = new ResearchTaskBo();
        org.springframework.beans.BeanUtils.copyProperties(stored, original);
        if (!paramsHash(original).equals(paramsHash(bo))
            || !java.util.Objects.equals(stored.getCreateBy(), AuditUsers.currentUserOrNull())) {
            throw new ServiceException("相同幂等键的请求参数或请求用户不一致（QPF-IDEMP-001）");
        }
        return stored.getPkId();
    }

    private List<String> splitCsv(String csv) {
        List<String> parts = new ArrayList<>();
        if (StrUtil.isBlank(csv)) {
            return parts;
        }
        for (String part : csv.split(",")) {
            if (StrUtil.isNotBlank(part)) {
                parts.add(part.trim());
            }
        }
        return parts;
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

    private <E extends Enum<E>> E parseEnum(Class<E> enumClass, String raw) {
        if (StrUtil.isBlank(raw)) {
            return null;
        }
        for (E item : enumClass.getEnumConstants()) {
            if (item.name().equalsIgnoreCase(raw.trim())) {
                return item;
            }
        }
        return null;
    }

    private void fillTaskTexts(ResearchTaskVo vo) {
        vo.setStatusText(ResearchTaskStatus.descOf(vo.getStatus()));
        vo.setTaskTypeText(ResearchTaskType.descOf(vo.getTaskType()));
        vo.setResearchPeriodText(ResearchPeriod.descOf(vo.getResearchPeriod()));
        vo.setEntryTypeText(CandidateEntryType.descOf(vo.getEntryType()));
        vo.setAssetTypeText(ResearchAssetType.descOf(vo.getAssetType()));
        vo.setExecutionRouteText(ExecutionRoute.descOf(vo.getExecutionRoute()));
        vo.setNotifyStatusText(TaskNotifyStatus.descOf(vo.getNotifyStatus()));
    }

    private <T> List<List<T>> partition(List<T> list, int size) {
        List<List<T>> parts = new ArrayList<>();
        if (list == null || list.isEmpty()) {
            return parts;
        }
        for (int i = 0; i < list.size(); i += size) {
            parts.add(list.subList(i, Math.min(i + size, list.size())));
        }
        return parts;
    }
}
