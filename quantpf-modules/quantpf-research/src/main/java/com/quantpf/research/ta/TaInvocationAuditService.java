package com.quantpf.research.ta;

import cn.hutool.core.lang.Snowflake;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TA-1 调用留痕（详设 §5.3）。
 *
 * <p><b>一次批次只有一行</b>：{@code uk_invocation_idem(idempotency_key)} 是单列唯一键，
 * 幂等键固定取 PCode；重试只能 {@code UPDATE} 同一行，禁止每试 {@code INSERT} 一行。</p>
 *
 * <p>状态取值受 {@code ck_invocation_status} 约束，只有
 * {@code INITIATED/STREAMING/FINISHED/ERROR/TIMEOUT} 五个值：</p>
 * <ul>
 *   <li>调用前 → {@code INITIATED}</li>
 *   <li>200 且解析成功 → {@code FINISHED}</li>
 *   <li>不可重试失败、或第 4 次失败 → {@code ERROR}</li>
 *   <li>超时/连接中断/结果未知 → {@code TIMEOUT}</li>
 * </ul>
 *
 * <p>不在本表保存 secret、完整请求体或原始响应；只留脱敏摘要。</p>
 */
@Service
public class TaInvocationAuditService {

    private final JdbcTemplate jdbc;
    private final Snowflake ids;
    private final JsonMapper json = JsonMapper.builder().build();

    public TaInvocationAuditService(JdbcTemplate jdbc, Snowflake ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    /**
     * 发起前落一行（已存在则重置为 INITIATED，不新增行）。
     *
     * @param submission 本次投递的最小留痕信息
     * @param actor      操作人
     * @return 幂等键（= PCode），后续 UPDATE 用它定位
     */
    public String begin(Submission submission, long actor) {
        var envelope = new LinkedHashMap<String, Object>();
        envelope.put("pcode", submission.pcode());
        envelope.put("market", submission.market());
        envelope.put("analysisDate", submission.analysisDate());
        envelope.put("assetCount", submission.assetCount());
        jdbc.update("""
            INSERT INTO quantpf_dify_invocation(pk_id,invocation_id,request_id,idempotency_key,seminar_task_id,ta_batch_id,
                pcode,content_hash,grant_id,dify_app_type,workflow_name,schema_version,inputs_hash,inputs_envelope,
                status,started_at,create_by,update_by)
            VALUES (?,?,?,?,?,?,?,?,?,'workflow','ta-workflow',?,?,?,'INITIATED',UTC_TIMESTAMP(),?,?)
            ON DUPLICATE KEY UPDATE status='INITIATED',http_status=NULL,error_code=NULL,duration_ms=NULL,
                action=NULL,items_count=NULL,tas_codes=NULL,dify_run_id=NULL,finished_at=NULL,
                started_at=UTC_TIMESTAMP(),update_by=?,update_time=UTC_TIMESTAMP()
            """, ids.nextId(), Long.toString(ids.nextId()), "req-ta1-" + submission.pcode(), submission.pcode(),
            submission.taskId(), submission.batchId(), submission.pcode(), submission.contentHash(), submission.grantId(),
            TaWorkflowRequestBuilder.SCHEMA, submission.bodyHash(), json.writeValueAsString(envelope),
            actor, actor, actor);
        return submission.pcode();
    }

    /**
     * 一次投递的最小留痕信息；不使用完整请求体，避免把业务 payload 写入日志表。
     *
     * @param taskId      研讨任务
     * @param batchId     TA 批次
     * @param pcode       PCode，同时作为幂等键
     * @param market      TA 市场
     * @param analysisDate 市场本地分析日
     * @param assetCount  标的数
     * @param contentHash {@code ta_content_hash}
     * @param grantId     外发授权 ID
     * @param bodyHash    outbox {@code body_hash}，作为 {@code inputs_hash}
     */
    public record Submission(long taskId, long batchId, String pcode, String market, String analysisDate,
                             int assetCount, String contentHash, String grantId, String bodyHash) {
    }

    /**
     * 受理成功。
     *
     * @param pcode     幂等键
     * @param receipt   已通过校验的回执
     * @param httpStatus HTTP 状态码
     * @param durationMs 耗时
     * @param actor      操作人
     */
    public void accepted(String pcode, TaWorkflowReceipt receipt, int httpStatus, long durationMs, long actor) {
        jdbc.update("""
            UPDATE quantpf_dify_invocation SET status='FINISHED',dify_run_id=?,http_status=?,action=?,items_count=?,
                tas_codes=?,duration_ms=?,finished_at=UTC_TIMESTAMP(),update_by=?,update_time=UTC_TIMESTAMP()
            WHERE idempotency_key=?
            """, receipt.difyRunId(), httpStatus, receipt.action(), receipt.items().size(),
            codes(receipt.items()), durationMs, actor, pcode);
    }

    /**
     * 失败留痕。
     *
     * @param pcode      幂等键
     * @param status     {@code ERROR} 或 {@code TIMEOUT}
     * @param httpStatus HTTP 状态码，未知时为 {@code null}
     * @param errorCode  稳定错误分类码
     * @param durationMs 耗时
     * @param actor      操作人
     */
    public void failed(String pcode, String status, Integer httpStatus, String errorCode, long durationMs, long actor) {
        jdbc.update("""
            UPDATE quantpf_dify_invocation SET status=?,http_status=?,error_code=?,duration_ms=?,
                finished_at=UTC_TIMESTAMP(),update_by=?,update_time=UTC_TIMESTAMP()
            WHERE idempotency_key=?
            """, status, httpStatus, errorCode, durationMs, actor, pcode);
    }

    private String codes(List<TaWorkflowReceipt.Item> items) {
        List<String> codes = items.stream().map(TaWorkflowReceipt.Item::tasCode).toList();
        return json.writeValueAsString(codes);
    }

    /**
     * 允许写入的状态白名单，与 {@code ck_invocation_status} 保持一致。
     *
     * @param status 候选状态
     * @return 归一化后的状态
     */
    public static String statusOrThrow(String status) {
        Map<String, String> allowed = Map.of("INITIATED", "INITIATED", "STREAMING", "STREAMING",
            "FINISHED", "FINISHED", "ERROR", "ERROR", "TIMEOUT", "TIMEOUT");
        String normalized = allowed.get(status);
        if (normalized == null) {
            throw new IllegalArgumentException("未登记的调用留痕状态");
        }
        return normalized;
    }
}