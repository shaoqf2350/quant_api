package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.core.utils.StringUtils;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 集成回调日志（只读排障页）。
 *
 * <p>数据来源 {@code quantpf_research_integration_inbox}：PS-1 报告回写 / PS-2 研讨事件的验签后收件箱。
 * 本控制器<b>只提供 GET</b>，不重放、不改状态、不删除，也不返回签名摘要 / nonce / 密钥材料。</p>
 *
 * <p>用途：QPF-08 事件此前没有前端入口，TA 侧报文被拒或状态异常时只能查库翻日志；
 * 本页把 PENDING / QUARANTINED / 被拒原因（{@code last_error}、{@code remark}）直接暴露给排障人员。</p>
 */
@Tag(name = "集成回调日志", description = "PS-1/PS-2 回调收件箱只读排障")
@RestController
@RequestMapping("/api/quant/integration/callback-log")
public class QuantpfIntegrationCallbackLogController {

    /** 收件箱表名（固定，不接受请求参数拼接表名）。 */
    private static final String TABLE = "quantpf_research_integration_inbox";
    private static final int MAX_PAGE_SIZE = 200;
    private static final int DEFAULT_PAGE_SIZE = 20;

    private static final String LIST_COLUMNS = """
        pk_id,request_id,event_id,event_type,event_sequence,tas_code,task_id,ta_batch_id,status,
        processing_result,receipt_http_status,last_error_code,remark,received_at,processed_at,quarantined_at
        """;

    private final JdbcTemplate jdbc;

    public QuantpfIntegrationCallbackLogController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 分页列表（只读）。 */
    @SaCheckPermission("quant:integration:callbackLog:list")
    @Operation(summary = "回调日志分页（只读）")
    @GetMapping("/page")
    public R<PageResult<Map<String, Object>>> page(
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String processingResult,
        @RequestParam(required = false) String eventType,
        @RequestParam(required = false) String requestId,
        @RequestParam(required = false) String tasCode,
        @RequestParam(required = false) String keyword,
        PageQuery page) {
        int pageNum = page.getPageNum() == null ? 1 : Math.max(1, page.getPageNum());
        int pageSize = page.getPageSize() == null ? DEFAULT_PAGE_SIZE
            : Math.min(Math.max(1, page.getPageSize()), MAX_PAGE_SIZE);

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();
        eq(where, params, "status", status);
        eq(where, params, "processing_result", processingResult);
        eq(where, params, "event_type", eventType);
        like(where, params, "request_id", requestId);
        like(where, params, "tas_code", tasCode);
        if (StringUtils.isNotBlank(keyword)) {
            where.append(" AND (event_id LIKE ? ESCAPE '!' OR request_id LIKE ? ESCAPE '!'"
                + " OR last_error LIKE ? ESCAPE '!' OR remark LIKE ? ESCAPE '!')");
            String like = "%" + escape(keyword.trim()) + "%";
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }

        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM " + TABLE + where, Long.class, params.toArray());
        List<Object> queryParams = new ArrayList<>(params);
        queryParams.add(pageSize);
        queryParams.add((long) (pageNum - 1) * pageSize);
        List<Map<String, Object>> rows = jdbc.query(
            "SELECT " + LIST_COLUMNS + " FROM " + TABLE + where
                + " ORDER BY received_at DESC,pk_id DESC LIMIT ? OFFSET ?",
            (rs, n) -> listRow(rs), queryParams.toArray());
        return R.ok(PageResult.build(rows, total == null ? 0L : total));
    }

    /** 单条详情（含脱敏 body / 首次回执）。 */
    @SaCheckPermission("quant:integration:callbackLog:query")
    @Operation(summary = "回调日志详情（只读）")
    @GetMapping("/{id}")
    public R<Map<String, Object>> detail(@PathVariable("id") long id) {
        List<Map<String, Object>> rows = jdbc.query("""
            SELECT pk_id,request_id,event_id,event_type,status,processing_result,event_sequence,tas_code,
                   task_id,ta_batch_id,external_run_id,environment,provider,service_principal,
                   schema_version,occurred_at,received_at,verified_at,processed_at,quarantined_at,
                   receipt_http_status,receipt_body,body,body_hash,signature_key_id,
                   last_error_code,last_error,remark,
                   attempt_count,max_attempts,lease_owner,next_retry_at
              FROM quantpf_research_integration_inbox WHERE pk_id=?
            """, (rs, n) -> detailRow(rs), id);
        if (rows.isEmpty()) {
            return R.fail("记录不存在或已被清理");
        }
        return R.ok(rows.getFirst());
    }

    private static void eq(StringBuilder where, List<Object> params, String column, String value) {
        if (StringUtils.isNotBlank(value)) {
            where.append(" AND ").append(column).append("=?");
            params.add(value.trim());
        }
    }

    private static void like(StringBuilder where, List<Object> params, String column, String value) {
        if (StringUtils.isNotBlank(value)) {
            where.append(" AND ").append(column).append(" LIKE ? ESCAPE '!'");
            params.add("%" + escape(value.trim()) + "%");
        }
    }

    private static String escape(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static Map<String, Object> listRow(ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong("pk_id"));
        m.put("requestId", rs.getString("request_id"));
        m.put("eventId", rs.getString("event_id"));
        m.put("eventType", rs.getString("event_type"));
        m.put("eventSequence", rs.getObject("event_sequence"));
        m.put("tasCode", rs.getString("tas_code"));
        m.put("taskId", rs.getObject("task_id"));
        m.put("taBatchId", rs.getObject("ta_batch_id"));
        m.put("status", rs.getString("status"));
        m.put("processingResult", rs.getString("processing_result"));
        m.put("receiptHttpStatus", rs.getObject("receipt_http_status"));
        m.put("lastErrorCode", rs.getString("last_error_code"));
        m.put("remark", rs.getString("remark"));
        m.put("receivedAt", rs.getString("received_at"));
        m.put("processedAt", rs.getString("processed_at"));
        m.put("quarantinedAt", rs.getString("quarantined_at"));
        return m;
    }

    private static Map<String, Object> detailRow(ResultSet rs) throws SQLException {
        Map<String, Object> m = listRow(rs);
        m.put("externalRunId", rs.getString("external_run_id"));
        m.put("environment", rs.getString("environment"));
        m.put("provider", rs.getString("provider"));
        m.put("servicePrincipal", rs.getString("service_principal"));
        m.put("schemaVersion", rs.getString("schema_version"));
        m.put("occurredAt", rs.getString("occurred_at"));
        m.put("verifiedAt", rs.getString("verified_at"));
        m.put("body", rs.getString("body"));
        m.put("bodyHash", rs.getString("body_hash"));
        m.put("signatureKeyId", rs.getString("signature_key_id"));
        m.put("receiptBody", rs.getString("receipt_body"));
        m.put("lastError", rs.getString("last_error"));
        m.put("attemptCount", rs.getObject("attempt_count"));
        m.put("maxAttempts", rs.getObject("max_attempts"));
        m.put("leaseOwner", rs.getString("lease_owner"));
        m.put("nextRetryAt", rs.getString("next_retry_at"));
        return m;
    }
}
