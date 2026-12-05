package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.research.ta.ops.LocalStateMergeService;
import com.quantpf.research.ta.ops.SeminarTaReconcileScheduler;
import com.quantpf.research.ta.ops.TaQueryResponse;
import com.quantpf.research.ta.ops.TaReconcileJob;
import org.dromara.common.core.domain.R;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TA-2 查询 / TA-3 对账 / 异常列表（5B）。HTTP 恒 200，错误走 {@code R.code}（与 4B-2 一致）。
 */
@RestController
@RequestMapping("/api/quant/research/seminar")
public class QuantResearchSeminarTaController {

    private static final String PERM = "quant:research:seminar:ta:";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final SeminarTaReconcileScheduler scheduler;
    private final TaReconcileJob job;
    private final LocalStateMergeService mergeService;
    private final JdbcTemplate jdbc;

    public QuantResearchSeminarTaController(SeminarTaReconcileScheduler scheduler, TaReconcileJob job,
                                            LocalStateMergeService mergeService, JdbcTemplate jdbc) {
        this.scheduler = scheduler;
        this.job = job;
        this.mergeService = mergeService;
        this.jdbc = jdbc;
    }

    /** 单批查询（TA-2 四态 + 本地三态合并，共 7 个字段）。 */
    @SaCheckPermission(PERM + "query")
    @Log(title = "查询 TA 状态", businessType = BusinessType.OTHER)
    @PostMapping("/ta-batches/{id}/query")
    public R<Map<String, Object>> query(@PathVariable long id, @RequestBody Map<String, String> body) {
        String pcode = body == null ? null : body.get("pcode");
        String tasCode = body == null ? null : body.get("tasCode");
        if (pcode == null || pcode.isBlank() || tasCode == null || tasCode.isBlank()) {
            return R.fail("INVALID_PARAM");
        }
        TaQueryResponse response = scheduler.queryOne(id, pcode, tasCode);
        LocalStateMergeService.LocalState local = mergeService.merge(id, tasCode);
        // 必须 LinkedHashMap：attempts/updatedAt 在 QUEUED 阶段为 null，Map.of 会 NPE
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("externalStatus", String.valueOf(response.externalStatus()));
        result.put("artifactStatus", String.valueOf(response.artifactStatus()));
        result.put("attempts", response.attempts());
        result.put("updatedAt", response.updatedAt());
        result.put("validationStatus", local.validationStatus());
        result.put("humanReviewStatus", local.humanReviewStatus());
        result.put("businessStatus", local.businessStatus());
        return R.ok(result);
    }

    /** 触发对账（TA-3，走 TaReconcileJob.runOnce，含翻页与审计）。 */
    @SaCheckPermission(PERM + "reconcile")
    @Log(title = "触发 TA 对账", businessType = BusinessType.OTHER)
    @PostMapping("/ta/reconcile")
    public R<Map<String, Object>> reconcile(@RequestBody(required = false) Map<String, Object> body) {
        String dateFrom = body == null ? null : (String) body.get("dateFrom");
        String dateTo = body == null ? null : (String) body.get("dateTo");
        if (dateFrom == null || dateTo == null) {
            LocalDate today = LocalDate.now(ZONE);
            dateFrom = today.minusDays(1).toString();
            dateTo = today.toString();
        }
        TaReconcileJob.ReconcileSummary summary = job.runOnce(dateFrom, dateTo);
        if ("UNAVAILABLE".equals(summary.code())) {
            return R.fail("TA_OUTBOUND_UNAVAILABLE");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("pages", summary.pages());
        result.put("tasks", summary.tasks());
        result.put("anomalies", summary.anomalies());
        result.put("code", summary.code());
        return R.ok(result);
    }

    /** 异常列表。 */
    @SaCheckPermission(PERM + "anomaly:view")
    @GetMapping("/ta-anomalies")
    public R<List<Map<String, Object>>> anomalies(@RequestParam(defaultValue = "1") int pageNum,
                                                  @RequestParam(defaultValue = "10") int pageSize,
                                                  @RequestParam(required = false) String status,
                                                  @RequestParam(required = false) String anomalyType) {
        String sql = "SELECT pk_id,ta_batch_id,tas_code,anomaly_type,status,detected_at "
            + "FROM quantpf_research_ta_anomaly "
            + "WHERE (? IS NULL OR status=?) AND (? IS NULL OR anomaly_type=?) "
            + "ORDER BY pk_id DESC LIMIT ? OFFSET ?";
        return R.ok(jdbc.queryForList(sql, status, status, anomalyType, anomalyType, pageSize,
            (pageNum - 1) * pageSize));
    }

    /** 忽略异常。 */
    @SaCheckPermission(PERM + "anomaly:ignore")
    @Log(title = "忽略 TA 异常", businessType = BusinessType.UPDATE)
    @PostMapping("/ta-anomalies/{id}/ignore")
    public R<Void> ignore(@PathVariable long id) {
        // 异常表没有 update_time 列，只有 resolved_at
        jdbc.update("UPDATE quantpf_research_ta_anomaly SET status='IGNORED',resolved_at=UTC_TIMESTAMP(3) "
            + "WHERE pk_id=?", id);
        return R.ok();
    }
}