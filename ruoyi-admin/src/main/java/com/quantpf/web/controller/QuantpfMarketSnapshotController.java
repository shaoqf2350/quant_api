package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.marketdata.snapshot.MarketDailySnapshotService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.R;
import org.dromara.common.core.utils.StringUtils;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.dromara.common.redis.annotation.RepeatSubmit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 每日盘口快照查询控制器（Step 2A / REQ-05）。
 */
@Tag(name = "每日盘口快照", description = "展示每日估值（PE/PB/股息率）、换手率与市值快照")
@RestController
@RequestMapping("/api/quant/market/snapshot")
@RequiredArgsConstructor
public class QuantpfMarketSnapshotController {

    private final JdbcTemplate jdbcTemplate;
    private final MarketDailySnapshotService marketDailySnapshotService;

    /** 快照构建请求（P9）：交易日可空，空则取库内最新有日线的交易日。 */
    public record SnapshotBuildRequest(String tradeDate) {
    }

    /**
     * 手动构建某个交易日的收盘快照（P9）。
     *
     * <p>正常由 XXL-JOB {@code marketDailySnapshotJob} 在收盘后自动执行；
     * 本接口用于**补跑**（如某天任务失败、或历史区间回补），因此保留给运维手动触发。
     * 幂等：同一天重复调用只会 UPDATE 既有快照，不产生重复行。</p>
     */
    @SaCheckPermission("quant:market:edit")
    @RepeatSubmit
    @Log(title = "日频快照构建", businessType = BusinessType.INSERT)
    @Operation(summary = "构建指定交易日的收盘快照（幂等，可重复调用）")
    @PostMapping("/build")
    public R<MarketDailySnapshotService.SnapshotResult> build(
        @Valid @RequestBody(required = false) SnapshotBuildRequest request) {
        String tradeDate = request == null ? null : request.tradeDate();
        return R.ok(marketDailySnapshotService.buildDailySnapshot(tradeDate));
    }

    @SaCheckPermission("quant:market:view")
    @Operation(summary = "分页查询每日盘口快照")
    @GetMapping("/list")
    public R<Map<String, Object>> list(@RequestParam(required = false) Long instrumentId,
                                       @RequestParam(required = false) String tradeDateStart,
                                       @RequestParam(required = false) String tradeDateEnd,
                                       @RequestParam(defaultValue = "1") int pageNum,
                                       @RequestParam(defaultValue = "10") int pageSize) {
        int safePage = Math.max(pageNum, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        int offset = (safePage - 1) * safeSize;

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (instrumentId != null) {
            where.append(" AND s.instrument_id = ?");
            args.add(instrumentId);
        }
        if (StringUtils.isNotBlank(tradeDateStart)) {
            where.append(" AND s.trade_date >= ?");
            args.add(tradeDateStart.trim());
        }
        if (StringUtils.isNotBlank(tradeDateEnd)) {
            where.append(" AND s.trade_date <= ?");
            args.add(tradeDateEnd.trim());
        }

        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM quantpf_market_snapshot s" + where, Long.class, args.toArray());

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add(offset);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
            "SELECT s.pk_id AS pkId, s.instrument_id AS instrumentId, i.instrument_code AS instrumentCode, " +
            "i.instrument_name AS instrumentName, s.trade_date AS tradeDate, " +
            "s.turnover_rate AS turnoverRate, s.pe_ttm AS peTtm, s.dv_ratio AS dvRatio, " +
            "JSON_UNQUOTE(JSON_EXTRACT(s.payload, '$.pe')) AS pe, " +
            "JSON_UNQUOTE(JSON_EXTRACT(s.payload, '$.pb')) AS pb, " +
            "JSON_UNQUOTE(JSON_EXTRACT(s.payload, '$.totalMv')) AS totalMv, " +
            "s.available_at AS availableAt, s.create_time AS createTime " +
            "FROM quantpf_market_snapshot s " +
            "LEFT JOIN quantpf_instrument i ON i.pk_id = s.instrument_id" +
            where + " ORDER BY s.trade_date DESC, s.pk_id DESC LIMIT ? OFFSET ?",
            pageArgs.toArray());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rows", rows);
        result.put("total", total == null ? 0L : total);
        return R.ok(result);
    }
}
