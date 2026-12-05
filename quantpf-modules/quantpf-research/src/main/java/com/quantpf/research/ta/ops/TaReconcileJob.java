package com.quantpf.research.ta.ops;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * TA-3 每日对账 job（详设 §5.5）：06:00 Asia/Shanghai，对账「前一日 + 当日」。
 */
@Component
public class TaReconcileJob {

    private static final Logger LOG = LoggerFactory.getLogger(TaReconcileJob.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final TaOpsProperties properties;
    private final TaReconcileClient client;
    private final TaReconcileComparator comparator;
    private final JdbcTemplate jdbc;

    public TaReconcileJob(TaOpsProperties properties, TaReconcileClient client, TaReconcileComparator comparator,
                          JdbcTemplate jdbc) {
        this.properties = properties;
        this.client = client;
        this.comparator = comparator;
        this.jdbc = jdbc;
    }

    /**
     * 汇总结果。
     *
     * @param pages     页数
     * @param tasks     任务数
     * @param anomalies 异常数
     * @param code      结果码
     */
    public record ReconcileSummary(int pages, int tasks, int anomalies, String code) {
    }

    /** 每日 06:00（Asia/Shanghai）自动对账。 */
    @Scheduled(cron = "0 0 6 * * *", zone = "Asia/Shanghai")
    void reconcileDaily() {
        LocalDate today = LocalDate.now(ZONE);
        runOnce(today.minusDays(1).toString(), today.toString());
    }

    /**
     * 对账指定区间（供 REST 与定时任务复用）。
     *
     * @param dateFrom 起始日
     * @param dateTo   结束日
     * @return 汇总
     */
    public ReconcileSummary runOnce(String dateFrom, String dateTo) {
        if (!properties.isEnabled() || !properties.usable()) {
            return new ReconcileSummary(0, 0, 0, "UNAVAILABLE");
        }
        int pages = 0;
        int tasks = 0;
        int anomalies = 0;
        String cursor = null;
        try {
            do {
                TaReconcileResponse response = client.reconcile(new TaReconcileCommand(dateFrom, dateTo, null,
                    cursor, 100));
                if (response == null || response.tasks() == null) {
                    break;
                }
                pages++;
                for (TaReconcileResponse.Task task : response.tasks()) {
                    tasks++;
                    anomalies += compareTask(task);
                }
                cursor = response.nextCursor();
            } while (cursor != null && pages < 50);
            audit(dateFrom, dateTo, "OK", pages, tasks, anomalies);
        } catch (RuntimeException ex) {
            LOG.warn("TA-3 对账失败：from={}，to={}，error={}", dateFrom, dateTo, ex.getClass().getSimpleName());
            audit(dateFrom, dateTo, "FAILED", pages, tasks, anomalies);
            return new ReconcileSummary(pages, tasks, anomalies, "FAILED");
        }
        LOG.info("TA-3 完成：from={}，to={}，pages={}，tasks={}，anomalies={}", dateFrom, dateTo, pages, tasks,
            anomalies);
        return new ReconcileSummary(pages, tasks, anomalies, "OK");
    }

    private int compareTask(TaReconcileResponse.Task task) {
        Long batchId = jdbc.query("""
            SELECT pk_id FROM quantpf_research_seminar_ta_batch WHERE pcode=? LIMIT 1
            """, rs -> rs.next() ? rs.getLong(1) : null, task.pCode());
        if (batchId == null) {
            LOG.warn("TA-3 未知批次：PCode={}", task.pCode());
            return 0;
        }
        int anomalies = comparator.compare(batchId, List.of(task));
        jdbc.update("UPDATE quantpf_research_seminar_ta_batch SET last_reconciled_at=UTC_TIMESTAMP(3),"
            + "update_time=UTC_TIMESTAMP(3) WHERE pk_id=?", batchId);
        return anomalies;
    }

    private void audit(String dateFrom, String dateTo, String result, int pages, int tasks, int anomalies) {
        try {
            // detail 是 JSON 列：写裸字符串会 DataIntegrityViolationException，必须走 JSON_OBJECT
            jdbc.update("""
                INSERT INTO quantpf_audit_record(request_id,actor_id,action,aggregate_type,aggregate_id,result,detail,
                    occurred_at)
                VALUES (?, '0','seminar.ta.reconcile','SEMINAR_TA_BATCH',?,?,JSON_OBJECT('pages',?,'tasks',?, 'anomalies',?),
                    UTC_TIMESTAMP(6))
                """, java.util.UUID.randomUUID().toString(), dateFrom + "~" + dateTo, result, pages, tasks,
                anomalies);
        } catch (RuntimeException ex) {
            LOG.warn("TA-3 审计写入失败（best-effort）：{}", ex.getClass().getSimpleName());
        }
    }
}