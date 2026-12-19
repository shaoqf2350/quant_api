package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.research.reference.ResearchMarketCapabilitySupport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.R;
import org.dromara.common.core.utils.StringUtils;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 市场能力分类配置控制器（Step 2A / REQ-03）。
 *
 * <p>2026-12-16（门禁2 准备链 WP0）：原页面只配 {@code quantpf_market_capability}（初筛/外发两个开关），
 * 而研讨准备实际校验的是 {@code quantpf_research_market_capability}（RESOLVE/SNAPSHOT/SCREEN/EXTERNAL_RESEARCH）。
 * 本次补充“研究取数能力（白名单）”的只读列表与启停接口；只能切换已有行，不能借接口新增任意
 * 市场/资产/用途组合，避免绕过白名单。</p>
 */
@Slf4j
@Tag(name = "市场能力配置", description = "股市/期货/美股/外汇等市场能力开关管理")
@RestController
@RequestMapping("/api/quant/market-capability")
@RequiredArgsConstructor
public class QuantpfMarketCapabilityController {

    private static final Map<String, String> MARKET_NAMES = Map.of(
        "CN_STOCK", "中国内地股票", "US_STOCK", "美股", "CN_FUTURES", "国内期货",
        "GLOBAL_FUTURES", "海外期货", "FOREX", "外汇", "GOLD", "黄金", "ETF", "ETF");
    private static final Map<String, String> ASSET_NAMES = Map.of(
        "STOCK", "股票", "FUTURES", "期货", "OPTION", "期权", "FUND", "基金",
        "BOND", "债券", "FOREX", "外汇", "CRYPTO", "加密货币", "SPOT", "现货",
        "INDEX", "指数", "OTHER", "其他");
    private static final Map<String, String> USE_NAMES = Map.of(
        "RESOLVE", "标的解析", "SNAPSHOT", "盘口快照", "SCREEN", "初筛选股",
        "EXTERNAL_RESEARCH", "外部研判");

    private final JdbcTemplate jdbcTemplate;
    /**
     * 已注册的研究能力适配器（由各模块的 ResearchMarketCapabilitySupport 实现提供）。
     * 只用于在页面上提示“本能力是否有适配器支持”，不构成授权本身。
     */
    private final List<ResearchMarketCapabilitySupport> researchAdapters;

    @SaCheckPermission("quant:market:capability:list")
    @Operation(summary = "市场能力配置列表")
    @GetMapping("/list")
    public R<List<Map<String, Object>>> list(@RequestParam(required = false) String marketCode,
                                             @RequestParam(required = false) String status) {
        StringBuilder sql = new StringBuilder(
            "SELECT pk_id AS pkId, market_code AS marketCode, market_name AS marketName, " +
            "asset_category AS assetCategory, screen_enabled AS screenEnabled, " +
            "external_research_enabled AS externalResearchEnabled, status, remark, update_time AS updateTime " +
            "FROM quantpf_market_capability WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (StringUtils.isNotBlank(marketCode)) {
            sql.append(" AND market_code LIKE ?");
            args.add("%" + marketCode.trim() + "%");
        }
        if (StringUtils.isNotBlank(status)) {
            sql.append(" AND status = ?");
            args.add(status.trim());
        }
        sql.append(" ORDER BY pk_id ASC");
        return R.ok(jdbcTemplate.queryForList(sql.toString(), args.toArray()));
    }

    @SaCheckPermission("quant:market:capability:edit")
    @Operation(summary = "更新市场能力开关")
    @PutMapping
    public R<Void> update(@RequestBody Map<String, Object> body) {
        Object pkIdObj = body.get("pkId");
        if (pkIdObj == null) {
            return R.fail(400, "pkId 不能为空");
        }
        long pkId = Long.parseLong(String.valueOf(pkIdObj));
        int screenEnabled = toFlag(body.get("screenEnabled"));
        int externalEnabled = toFlag(body.get("externalResearchEnabled"));
        String status = body.get("status") == null ? "0" : String.valueOf(body.get("status")).trim();
        String remark = body.get("remark") == null ? null : String.valueOf(body.get("remark"));

        int updated = jdbcTemplate.update(
            "UPDATE quantpf_market_capability SET screen_enabled = ?, external_research_enabled = ?, " +
            "status = ?, remark = ?, update_time = UTC_TIMESTAMP(3) WHERE pk_id = ?",
            screenEnabled, externalEnabled, status, remark, pkId);
        if (updated == 0) {
            return R.fail(404, "市场能力配置不存在");
        }
        log.info("market_capability updated pkId={} screenEnabled={} externalEnabled={} status={}",
            pkId, screenEnabled, externalEnabled, status);
        return R.ok();
    }

    /**
     * 研究取数能力白名单列表（RESOLVE/SNAPSHOT/SCREEN/EXTERNAL_RESEARCH）。
     *
     * <p>返回字段 {@code adapterSupported} 表示服务端是否有适配器支持该（市场,资产,用途）；
     * 它独立于 {@code enabled}：即使开关为 0 也会给出，便于管理员判断“先配适配器还是先开开关”。
     * 适配器状态只做展示提示，真正门禁仍走 {@code ResearchReferenceService.requireCapability}。</p>
     */
    @SaCheckPermission("quant:market:capability:list")
    @Operation(summary = "研究取数能力白名单列表")
    @GetMapping("/research-capabilities")
    public R<List<Map<String, Object>>> researchCapabilities(@RequestParam(required = false) String marketCode) {
        StringBuilder sql = new StringBuilder(
            "SELECT pk_id AS pkId, market_code AS marketCode, asset_class AS assetClass, " +
            "capability_code AS capabilityCode, enabled, policy_version AS policyVersion, " +
            "disabled_reason AS disabledReason, update_time AS updateTime " +
            "FROM quantpf_research_market_capability WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (StringUtils.isNotBlank(marketCode)) {
            sql.append(" AND market_code LIKE ?");
            args.add("%" + marketCode.trim() + "%");
        }
        sql.append(" ORDER BY pk_id ASC");
        List<Map<String, Object>> rows = jdbcTemplate.query(sql.toString(), (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            String market = rs.getString("marketCode");
            String asset = rs.getString("assetClass");
            String use = rs.getString("capabilityCode");
            row.put("pkId", rs.getLong("pkId"));
            row.put("marketCode", market);
            row.put("marketName", MARKET_NAMES.getOrDefault(market, market));
            row.put("assetClass", asset);
            row.put("assetName", ASSET_NAMES.getOrDefault(asset, asset));
            row.put("capabilityCode", use);
            row.put("capabilityName", USE_NAMES.getOrDefault(use, use));
            row.put("enabled", rs.getInt("enabled"));
            row.put("policyVersion", rs.getString("policyVersion"));
            row.put("disabledReason", rs.getString("disabledReason"));
            row.put("adapterSupported", adapterSupported(market, asset, use));
            return row;
        }, args.toArray());
        return R.ok(rows);
    }

    /**
     * 启停研究取数能力（只允许切换已有行；不接受新增/改市场、资产、用途）。
     */
    @SaCheckPermission("quant:market:capability:edit")
    @Operation(summary = "启停研究取数能力")
    @PutMapping("/research-capabilities")
    public R<Void> updateResearchCapability(@RequestBody Map<String, Object> body) {
        Object pkIdObj = body.get("pkId");
        if (pkIdObj == null) {
            return R.fail(400, "pkId 不能为空");
        }
        long pkId;
        try {
            pkId = Long.parseLong(String.valueOf(pkIdObj));
        } catch (NumberFormatException ex) {
            return R.fail(400, "pkId 格式非法");
        }
        Integer exists = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM quantpf_research_market_capability WHERE pk_id = ?", Integer.class, pkId);
        if (exists == null || exists == 0) {
            return R.fail(404, "研究取数能力配置不存在");
        }
        int enabled = toFlag(body.get("enabled"));
        jdbcTemplate.update(
            "UPDATE quantpf_research_market_capability SET enabled = ?, update_time = UTC_TIMESTAMP(3) " +
            "WHERE pk_id = ?", enabled, pkId);
        log.info("research_market_capability updated pkId={} enabled={} operator={}", pkId, enabled,
            LoginHelper.getUsername());
        return R.ok();
    }

    /** 不把适配器异常暴露给前端；异常视为不可用（false）。 */
    private boolean adapterSupported(String market, String asset, String use) {
        if (researchAdapters == null) {
            return false;
        }
        for (ResearchMarketCapabilitySupport adapter : researchAdapters) {
            try {
                if (adapter.supports(market, asset, use)) {
                    return true;
                }
            } catch (RuntimeException ex) {
                log.warn("research capability adapter support check failed market={} asset={} use={} errorType={}",
                    market, asset, use, ex.getClass().getSimpleName());
            }
        }
        return false;
    }

    private static int toFlag(Object val) {
        if (val instanceof Boolean b) {
            return b ? 1 : 0;
        }
        if (val instanceof Number n) {
            return n.intValue() != 0 ? 1 : 0;
        }
        return "1".equals(String.valueOf(val)) || "true".equalsIgnoreCase(String.valueOf(val)) ? 1 : 0;
    }
}
