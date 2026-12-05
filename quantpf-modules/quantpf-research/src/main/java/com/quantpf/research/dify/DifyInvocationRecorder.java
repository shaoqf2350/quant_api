package com.quantpf.research.dify;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.quantpf.domain.entity.DifyInvocation;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.enums.InvocationStatus;
import com.quantpf.domain.persistence.mapper.DifyInvocationMapper;
import com.quantpf.research.support.AuditUsers;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import cn.hutool.core.lang.Snowflake;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Dify 调用留痕记录器（《详设_2 代码落地指导文档》§1.5-②，详设0 §5.10.2）。
 *
 * <p>调用时序铁律：<strong>先落 invocation(INITIATED) 再发起远程调用</strong>，顺序颠倒视为缺陷；
 * runId 回填、终态化（FINISHED/ERROR/TIMEOUT）全部为 LambdaUpdateWrapper 单表更新。</p>
 *
 * <p>安全红线：inputs_envelope 落库前脱敏（api-key/token/secret 等字段值替换为 ***）；
 * inputs_hash = 规范化 JSON 的 SHA-256，日志一律以 inputs_hash 代替全量输入（详设_2 §2.4）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DifyInvocationRecorder {

    /** error_body 落库截断长度（TEXT 列防溢出） */
    private static final int ERROR_BODY_MAX = 2000;

    /** 脱敏关键字（envelope 中命中即掩码值） */
    private static final String[] SENSITIVE_KEYS = {"api-key", "apikey", "api_key", "token", "secret", "password", "authorization"};

    private final DifyInvocationMapper invocationMapper;
    private final Snowflake snowflake;

    /**
     * 调用前落 INITIATED 留痕（必须在任何远程调用之前执行）。
     *
     * @param task            研究任务（非空）
     * @param workflowName    Dify Workflow 名称
     * @param inputsEnvelope  输入上下文（内部会脱敏后落库）
     * @return 已落库的 invocation 实体（含 pkId）
     */
    public DifyInvocation initiate(ResearchTask task, String workflowName, Map<String, Object> inputsEnvelope) {
        Map<String, Object> envelope = inputsEnvelope == null ? Map.of() : inputsEnvelope;
        String requestId = strOf(envelope.get("requestId"));
        if (StrUtil.isBlank(requestId)) {
            requestId = IdUtil.fastSimpleUUID();
        }
        // 每次执行尝试（含重试）独立幂等键：任务幂等键 + 本次 requestId，满足 uk_invocation_idem 且重试不冲突
        String idempotencyKey = StrUtil.blankToDefault(task.getIdempotencyKey(), task.getTaskCode()) + "-" + requestId;

        DifyInvocation invocation = new DifyInvocation();
        invocation.setPkId(snowflake.nextId());
        invocation.setInvocationId("INV-" + snowflake.nextId());
        invocation.setRequestId(requestId);
        invocation.setIdempotencyKey(idempotencyKey);
        invocation.setResearchTaskId(task.getPkId());
        invocation.setTaskType(task.getTaskType());
        invocation.setDifyAppType(StrUtil.blankToDefault(task.getDifyAppType(), "workflow"));
        invocation.setWorkflowName(workflowName);
        invocation.setWorkflowVersion(task.getWorkflowVersion());
        invocation.setPromptVersion(task.getPromptVersion());
        invocation.setSchemaVersion(task.getSchemaVersion());
        invocation.setInputsHash(inputsHash(envelope));
        invocation.setInputsEnvelope(JSONUtil.toJsonStr(sanitize(envelope)));
        invocation.setStatus(InvocationStatus.INITIATED.name());
        invocation.setStartedAt(LocalDateTime.now());
        invocation.setCreateBy(AuditUsers.currentUserOrNull());
        try {
            invocationMapper.insert(invocation);
        } catch (DuplicateKeyException e) {
            // 唯一键兜底（uk_invocation_id / uk_invocation_idem）：并发重复发起时查回原记录
            DifyInvocation exist = invocationMapper.selectOne(new LambdaQueryWrapper<DifyInvocation>()
                .eq(DifyInvocation::getIdempotencyKey, idempotencyKey));
            if (exist != null) {
                log.info("Dify 调用留痕幂等命中（唯一键兜底），invocationId={}", exist.getInvocationId());
                return exist;
            }
            throw e;
        }
        log.info("Dify 调用留痕已落库（INITIATED），invocationId={}，taskId={}，workflow={}，inputsHash={}",
            invocation.getInvocationId(), task.getPkId(), workflowName, invocation.getInputsHash());
        return invocation;
    }

    /**
     * 标记流式接收中（SSE 建连成功后；同步 invoke 场景可在调用前置位）。
     *
     * @param pkId invocation 主键
     */
    public void markStreaming(Long pkId) {
        updateStatus(pkId, InvocationStatus.STREAMING.name(), null, null, null);
    }

    /**
     * 终态化：调用成功（FINISHED），回填 runId/token/耗时/SSE 事件数。
     *
     * @param pkId       invocation 主键
     * @param difyRunId  Dify 侧 run/task id（可空）
     * @param tokens     token 消耗（可空）
     * @param durationMs 耗时毫秒（可空）
     * @param sseCount   SSE 事件数（可空）
     */
    public void markFinished(Long pkId, String difyRunId, Integer tokens, Long durationMs, Integer sseCount) {
        if (pkId == null) {
            return;
        }
        invocationMapper.update(null, new LambdaUpdateWrapper<DifyInvocation>()
            .eq(DifyInvocation::getPkId, pkId)
            .set(DifyInvocation::getStatus, InvocationStatus.FINISHED.name())
            .set(StrUtil.isNotBlank(difyRunId), DifyInvocation::getDifyRunId, difyRunId)
            .set(tokens != null, DifyInvocation::getTokensUsed, tokens)
            .set(durationMs != null, DifyInvocation::getDurationMs, durationMs)
            .set(sseCount != null, DifyInvocation::getSseEventCount, sseCount)
            .set(DifyInvocation::getFinishedAt, LocalDateTime.now())
            .set(DifyInvocation::getUpdateBy, AuditUsers.currentUserOrNull()));
    }

    /**
     * 终态化：调用失败（ERROR），落错误码与截断后的响应体。
     *
     * @param pkId      invocation 主键
     * @param errorCode 错误码（QPF-DIFY-00x 或 Dify 原始 code）
     * @param body      错误响应体/异常信息（截断保存）
     */
    public void markError(Long pkId, String errorCode, String body) {
        updateStatus(pkId, InvocationStatus.ERROR.name(), errorCode, StrUtil.sub(body, 0, ERROR_BODY_MAX), null);
    }

    /**
     * 终态化：调用超时（TIMEOUT）。
     *
     * @param pkId   invocation 主键
     * @param detail 超时说明
     */
    public void markTimeout(Long pkId, String detail) {
        updateStatus(pkId, InvocationStatus.TIMEOUT.name(), "QPF-DIFY-002", StrUtil.sub(detail, 0, ERROR_BODY_MAX), null);
    }

    private void updateStatus(Long pkId, String status, String errorCode, String errorBody, String difyRunId) {
        if (pkId == null) {
            return;
        }
        invocationMapper.update(null, new LambdaUpdateWrapper<DifyInvocation>()
            .eq(DifyInvocation::getPkId, pkId)
            .set(DifyInvocation::getStatus, status)
            .set(errorCode != null, DifyInvocation::getErrorCode, errorCode)
            .set(errorBody != null, DifyInvocation::getErrorBody, errorBody)
            .set(StrUtil.isNotBlank(difyRunId), DifyInvocation::getDifyRunId, difyRunId)
            .set(DifyInvocation::getFinishedAt, LocalDateTime.now())
            .set(DifyInvocation::getUpdateBy, AuditUsers.currentUserOrNull()));
    }

    /**
     * 输入 Envelope SHA-256：TreeMap 规范化（键有序）后取摘要，保证同参同哈希可防篡改比对。
     */
    private String inputsHash(Map<String, Object> envelope) {
        String canonical = JSONUtil.toJsonStr(new TreeMap<>(envelope));
        return DigestUtil.sha256Hex(canonical);
    }

    /**
     * envelope 脱敏：命中敏感关键字的字段值替换为 ***（深拷贝，不改原 Map）。
     */
    private Map<String, Object> sanitize(Map<String, Object> envelope) {
        Map<String, Object> copy = new LinkedHashMap<>(envelope.size());
        for (Map.Entry<String, Object> entry : envelope.entrySet()) {
            copy.put(entry.getKey(), isSensitive(entry.getKey()) ? "***" : entry.getValue());
        }
        return copy;
    }

    private boolean isSensitive(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase();
        for (String sensitive : SENSITIVE_KEYS) {
            if (lower.contains(sensitive)) {
                return true;
            }
        }
        return false;
    }

    private String strOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
