package com.quantpf.research.agent;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.common.dify.DifyResult;
import com.quantpf.domain.entity.AgentDebateMessage;
import com.quantpf.domain.entity.AgentRun;
import com.quantpf.domain.entity.DifyInvocation;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.enums.AgentResearchMode;
import com.quantpf.domain.enums.AgentRoleCode;
import com.quantpf.domain.enums.AgentRunStatus;
import com.quantpf.domain.enums.AgentStance;
import com.quantpf.domain.enums.ResearchTaskType;
import com.quantpf.domain.persistence.mapper.AgentDebateMessageMapper;
import com.quantpf.domain.persistence.mapper.AgentRunMapper;
import com.quantpf.research.config.ResearchProperties;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 智能体运行留痕记录器（《详设_2 代码落地指导文档》§1.5-③/④、§2.7-5/6）。
 *
 * <p>从 DifyResult.outputs 解析 agentRunId / status / roles* / tokens / duration / messages[] /
 * resultSummary（<strong>逐层判空，输出一律不可信</strong>），落 AgentRun + AgentDebateMessage（批量 insert，
 * 发言先经 {@link AgentResultNormalizer} 越权执行字段裁剪）。</p>
 *
 * <p>PARTIAL 必须列明缺失角色（rolesMissing 必填校验，缺失则 log.warn 标记），不得冒充完整辩论；
 * 幂等：uk_agent_run 唯一键兜底，重复输出返回既有记录。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentRunRecorder {

    /** result_summary/warnings 截断长度（TEXT 列防溢出） */
    private static final int SUMMARY_MAX = 60000;

    private final AgentRunMapper agentRunMapper;
    private final AgentDebateMessageMapper messageMapper;
    private final ResearchProperties researchProperties;
    private final Snowflake snowflake;

    /**
     * 从 Dify Workflow 输出记录智能体运行（仅辩论/智能体任务调用）。
     *
     * @param task       研究任务（非空）
     * @param invocation 本次 Dify 调用留痕（DDL 要求 invocation_id NOT NULL，为空时拒绝记录）
     * @param result     Dify 聚合输出（可空——空输出按 FAILED 记录留痕）
     * @return AgentRun 主键；无法记录（invocation 缺失/非智能体输出）时返回 null
     */
    public Long recordFromOutputs(ResearchTask task, DifyInvocation invocation, DifyResult result) {
        if (task == null) {
            return null;
        }
        if (invocation == null || invocation.getPkId() == null) {
            // 关联链断环（invocation 缺失）：输出永久停留 AI_DRAFT，不落 agent_run（详设0 §5.11）
            log.error("智能体运行留痕缺失 invocation 关联（关联链断环），拒绝落 agent_run：taskId={}", task.getPkId());
            return null;
        }
        Map<String, Object> outputs = result == null || result.getOutputs() == null ? Map.of() : result.getOutputs();
        String agentRunId = JsonSafe.str(firstNonNull(outputs.get("agentRunId"), outputs.get("agent_run_id"), result == null ? null : result.getTaskId()));
        if (StrUtil.isBlank(agentRunId)) {
            agentRunId = "AR-" + snowflake.nextId();
            log.warn("Dify 输出未含 agentRunId，本地发号补齐（对账链弱化留痕）：taskId={}，agentRunId={}", task.getPkId(), agentRunId);
        }
        // 幂等：uk_agent_run 已存在则直接返回既有记录（Dify 流恢复/重复消费不产生重复运行记录）
        AgentRun exist = agentRunMapper.selectOne(new LambdaQueryWrapper<AgentRun>()
            .eq(AgentRun::getAgentRunId, agentRunId)
            .last("LIMIT 1"));
        if (exist != null) {
            log.info("智能体运行留痕幂等命中：agentRunId={}，pkId={}", agentRunId, exist.getPkId());
            return exist.getPkId();
        }

        List<Map<String, Object>> rawMessages = JsonSafe.listOfMaps(firstNonNull(outputs.get("messages"), outputs.get("debateMessages")));
        AgentRun run = buildRun(task, invocation, outputs, agentRunId, rawMessages, result);
        try {
            agentRunMapper.insert(run);
        } catch (DuplicateKeyException e) {
            AgentRun dup = agentRunMapper.selectOne(new LambdaQueryWrapper<AgentRun>()
                .eq(AgentRun::getAgentRunId, agentRunId)
                .last("LIMIT 1"));
            if (dup != null) {
                log.info("智能体运行留痕幂等命中（唯一键兜底）：agentRunId={}，pkId={}", agentRunId, dup.getPkId());
                return dup.getPkId();
            }
            throw e;
        }
        int saved = saveMessages(run, rawMessages);
        log.info("智能体运行留痕完成：agentRunId={}，pkId={}，status={}，actualRounds={}，messages={}（拒收裁剪见告警日志）",
            run.getAgentRunId(), run.getPkId(), run.getStatus(), run.getActualRounds(), saved);
        return run.getPkId();
    }

    private AgentRun buildRun(ResearchTask task, DifyInvocation invocation, Map<String, Object> outputs,
                              String agentRunId, List<Map<String, Object>> rawMessages, DifyResult result) {
        AgentRun run = new AgentRun();
        run.setPkId(snowflake.nextId());
        run.setAgentRunId(agentRunId);
        run.setInvocationId(invocation.getPkId());
        run.setResearchTaskId(task.getPkId());
        run.setResearchMode(resolveResearchMode(task.getTaskType(), outputs));
        Integer maxRounds = JsonSafe.toInt(firstNonNull(outputs.get("maxRounds"), outputs.get("max_rounds")));
        run.setMaxRounds(maxRounds != null ? maxRounds : researchProperties.getAgent().getMaxDebateRounds());
        Integer actualRounds = JsonSafe.toInt(firstNonNull(outputs.get("actualRounds"), outputs.get("actual_rounds")));
        if (actualRounds == null) {
            actualRounds = maxRoundOf(rawMessages);
        }
        run.setActualRounds(actualRounds);
        String status = resolveStatus(outputs, result);
        run.setStatus(status);
        run.setRolesExpected(JsonSafe.truncate(toCsv(outputs.get("rolesExpected")), 255));
        run.setRolesCompleted(JsonSafe.truncate(toCsv(outputs.get("rolesCompleted")), 255));
        String rolesMissing = JsonSafe.truncate(toCsv(outputs.get("rolesMissing")), 255);
        String warnings = JsonSafe.truncate(JsonSafe.toJson(outputs.get("warnings")), 1000);
        // PARTIAL 必填校验：缺失角色未列明时 log.warn 标记（不得冒充完整辩论，详设_2 §2.7-6）
        if (AgentRunStatus.PARTIAL.name().equals(status) && StrUtil.isBlank(rolesMissing)) {
            log.warn("智能体运行 PARTIAL 但未列明缺失角色（违反详设_2 §2.7-6），已标记警告：agentRunId={}，taskId={}",
                agentRunId, task.getPkId());
            String mark = "[PARTIAL 未列明缺失角色，结果不完整不得当作完整辩论]";
            rolesMissing = null;
            warnings = StrUtil.isBlank(warnings) ? mark : JsonSafe.truncate(warnings + mark, 1000);
        }
        run.setRolesMissing(rolesMissing);
        run.setWarnings(warnings);
        run.setModelMetadata(JsonSafe.toJson(outputs.get("modelMetadata")));
        run.setTokensUsed(JsonSafe.toInt(firstNonNull(outputs.get("tokensUsed"), outputs.get("tokens"))));
        run.setDurationMs(JsonSafe.toLong(firstNonNull(outputs.get("durationMs"), outputs.get("duration_ms"))));
        run.setSubmittedAt(invocation.getStartedAt() != null ? invocation.getStartedAt() : LocalDateTime.now());
        run.setStartedAt(JsonSafe.toTime(firstNonNull(outputs.get("startedAt"), outputs.get("started_at"))));
        run.setFinishedAt(LocalDateTime.now());
        run.setResultSummary(JsonSafe.truncate(JsonSafe.toJson(firstNonNull(outputs.get("resultSummary"), outputs.get("summary"))), SUMMARY_MAX));
        run.setCreateBy(AuditUsers.currentUserOrNull());
        return run;
    }

    /**
     * 角色发言批量落库（原文保真 + 越权执行字段二次裁剪；缺 roleCode/content 的条目跳过留痕）。
     */
    private int saveMessages(AgentRun run, List<Map<String, Object>> rawMessages) {
        if (rawMessages.isEmpty()) {
            return 0;
        }
        Long operator = AuditUsers.currentUserOrNull();
        List<AgentDebateMessage> messages = new ArrayList<>(rawMessages.size());
        int order = 0;
        for (Map<String, Object> raw : rawMessages) {
            order++;
            AgentDebateMessage message = buildMessage(run, raw, operator, order);
            if (message != null) {
                messages.add(message);
            }
        }
        // 静态裁剪：含执行性字段的发言整条拒收（log.error 告警在 Normalizer 内）
        List<AgentDebateMessage> safe = AgentResultNormalizer.normalize(messages);
        if (!safe.isEmpty()) {
            messageMapper.insertBatch(safe);
        }
        return safe.size();
    }

    private AgentDebateMessage buildMessage(AgentRun run, Map<String, Object> raw, Long operator, int fallbackOrder) {
        String roleCode = JsonSafe.str(firstNonNull(raw.get("roleCode"), raw.get("role_code"), raw.get("role")));
        String content = JsonSafe.str(firstNonNull(raw.get("content"), raw.get("text"), raw.get("message")));
        if (StrUtil.isBlank(roleCode) || StrUtil.isBlank(content)) {
            log.warn("智能体发言缺少 roleCode/content，跳过该条：agentRunId={}，roleCode={}，hasContent={}",
                run.getAgentRunId(), roleCode, content != null);
            return null;
        }
        AgentDebateMessage message = new AgentDebateMessage();
        message.setPkId(snowflake.nextId());
        message.setAgentRunPk(run.getPkId());
        Integer roundNo = JsonSafe.toInt(firstNonNull(raw.get("roundNo"), raw.get("round_no"), raw.get("round")));
        message.setRoundNo(roundNo != null ? roundNo : 1);
        message.setRoleCode(normalizeRoleCode(roleCode));
        message.setStance(normalizeStance(JsonSafe.str(raw.get("stance"))));
        message.setContent(content);
        message.setCitations(JsonSafe.toJson(raw.get("citations")));
        // confidence_raw 原样保存：仅界面展示，禁止作为概率/评分/仓位依据（详设_2 §4.2 禁止项）
        message.setConfidenceRaw(JsonSafe.truncate(JsonSafe.str(raw.get("confidenceRaw")), 32));
        message.setTokensUsed(JsonSafe.toInt(raw.get("tokensUsed")));
        message.setModelName(JsonSafe.truncate(JsonSafe.str(raw.get("modelName")), 64));
        Integer createdOrder = JsonSafe.toInt(firstNonNull(raw.get("createdOrder"), raw.get("created_order")));
        message.setCreatedOrder(createdOrder != null ? createdOrder : fallbackOrder);
        message.setCreateBy(operator);
        return message;
    }

    /**
     * 角色编码归一：合法枚举名（大小写不敏感）保留；非法值原样截断保存（原文保真，不伪造角色）。
     */
    private String normalizeRoleCode(String raw) {
        for (AgentRoleCode role : AgentRoleCode.values()) {
            if (role.name().equalsIgnoreCase(raw.trim())) {
                return role.name();
            }
        }
        log.warn("智能体发言角色编码 [{}] 不在枚举清单，原样保存待人工核对", raw);
        return JsonSafe.truncate(raw.trim().toUpperCase(), 32);
    }

    private String normalizeStance(String raw) {
        if (raw == null) {
            return null;
        }
        for (AgentStance stance : AgentStance.values()) {
            if (stance.name().equalsIgnoreCase(raw.trim())) {
                return stance.name();
            }
        }
        return null;
    }

    /**
     * 运行状态解析：非法/缺失时按调用结果兜底（Dify workflow 成功 → SUCCEEDED；无输出 → FAILED）。
     */
    private String resolveStatus(Map<String, Object> outputs, DifyResult result) {
        String raw = JsonSafe.str(outputs.get("status"));
        if (raw != null) {
            for (AgentRunStatus status : AgentRunStatus.values()) {
                if (status.name().equalsIgnoreCase(raw.trim())) {
                    return status.name();
                }
            }
            log.warn("智能体运行状态 [{}] 非法（须为 AgentRunStatus 枚举），按输出有无兜底", raw);
        }
        boolean hasOutput = result != null && result.getOutputs() != null && !result.getOutputs().isEmpty();
        return hasOutput ? AgentRunStatus.SUCCEEDED.name() : AgentRunStatus.FAILED.name();
    }

    private String resolveResearchMode(String taskType, Map<String, Object> outputs) {
        String raw = JsonSafe.str(firstNonNull(outputs.get("researchMode"), outputs.get("research_mode")));
        if (raw != null) {
            for (AgentResearchMode mode : AgentResearchMode.values()) {
                if (mode.name().equalsIgnoreCase(raw.trim())) {
                    return mode.name();
                }
            }
        }
        // 按任务类型回推（研究模式与任务类型一一映射）
        if (ResearchTaskType.RISK_DEBATE.name().equals(taskType)) {
            return AgentResearchMode.RISK_DEBATE.name();
        }
        return AgentResearchMode.DEBATE.name();
    }

    private Integer maxRoundOf(List<Map<String, Object>> rawMessages) {
        Integer max = null;
        for (Map<String, Object> raw : rawMessages) {
            Integer round = JsonSafe.toInt(firstNonNull(raw.get("roundNo"), raw.get("round_no"), raw.get("round")));
            if (round != null && (max == null || round > max)) {
                max = round;
            }
        }
        return max;
    }

    /**
     * List/CSV 统一转逗号分隔字符串（角色清单列 VARCHAR(255)）。
     */
    private String toCsv(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Collection<?> collection) {
            List<String> parts = new ArrayList<>();
            for (Object item : collection) {
                if (item != null && StrUtil.isNotBlank(String.valueOf(item))) {
                    parts.add(String.valueOf(item).trim());
                }
            }
            return parts.isEmpty() ? null : String.join(",", parts);
        }
        String s = String.valueOf(value).trim();
        if (s.isEmpty()) {
            return null;
        }
        // JSON 数组字符串兜底（如 "[\"BULL\",\"BEAR\"]"）
        if (JSONUtil.isTypeJSONArray(s)) {
            try {
                return toCsv(JSONUtil.parseArray(s));
            } catch (Exception e) {
                log.debug("roles CSV 解析失败，原样截断保存：{}", e.getMessage());
            }
        }
        return s;
    }

    private Object firstNonNull(Object... values) {
        for (Object value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }
}
