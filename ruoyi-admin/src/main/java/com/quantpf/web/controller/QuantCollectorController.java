package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.collector.core.CollectorRunRepository;
import com.quantpf.collector.core.CollectorSourceRepository;
import com.quantpf.collector.core.CollectorWatchlistRepository;
import com.quantpf.collector.model.CollectorSource;
import com.quantpf.collector.model.WatchlistEntry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.R;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 临时多源采集管理（阶段 1：采集管理页面后端，仅管理角色可用）。
 *
 * <p>权限：查看 {@code quant:collector:view}，维护 A 股自选池 {@code quant:collector:edit}。
 * 源/路由配置在阶段 2 接入真实源时再开放编辑接口；本阶段只读展示源与健康状态。
 * 告警/运行日志只读，不含任何密钥或 Cookie。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/quant/collector")
@RequiredArgsConstructor
public class QuantCollectorController {

    private static final Pattern A_SHARE_SYMBOL = Pattern.compile("^[0-9]{6}$");

    private final CollectorSourceRepository sourceRepository;
    private final CollectorWatchlistRepository watchlistRepository;
    private final CollectorRunRepository runRepository;

    @SaCheckPermission("quant:collector:view")
    @GetMapping("/sources")
    public R<List<CollectorSource>> sources() {
        return R.ok(sourceRepository.listAll());
    }

    @SaCheckPermission("quant:collector:view")
    @GetMapping("/watchlist")
    public R<List<WatchlistEntry>> watchlist() {
        return R.ok(watchlistRepository.list());
    }

    @SaCheckPermission("quant:collector:edit")
    @PostMapping("/watchlist")
    public R<Void> addWatchlist(@RequestBody Map<String, Object> body) {
        String marketCode = trimmed(body.get("marketCode"));
        String symbol = trimmed(body.get("symbol"));
        if (marketCode == null || marketCode.isEmpty()) {
            marketCode = "CN_STOCK";
        }
        if (!"CN_STOCK".equals(marketCode)) {
            return R.fail(400, "A股自选池仅支持 CN_STOCK");
        }
        if (symbol == null || !A_SHARE_SYMBOL.matcher(symbol).matches()) {
            return R.fail(400, "symbol 必须是 6 位 A 股代码");
        }
        boolean newlyAdded = watchlistRepository.add(marketCode, symbol, LoginHelper.getUserId());
        log.info("collector watchlist added market={} symbol={} newlyAdded={} operator={}",
            marketCode, symbol, newlyAdded, LoginHelper.getUsername());
        return R.ok();
    }

    @SaCheckPermission("quant:collector:edit")
    @DeleteMapping("/watchlist")
    public R<Void> removeWatchlist(@RequestParam String marketCode, @RequestParam String symbol) {
        String market = marketCode == null ? "" : marketCode.trim();
        String sym = symbol == null ? "" : symbol.trim();
        if (!"CN_STOCK".equals(market) || !A_SHARE_SYMBOL.matcher(sym).matches()) {
            return R.fail(400, "参数非法：仅支持 CN_STOCK + 6 位 A 股代码");
        }
        boolean removed = watchlistRepository.remove(market, sym);
        if (!removed) {
            return R.fail(404, "自选池中不存在该条目");
        }
        log.info("collector watchlist removed market={} symbol={} operator={}", market, sym,
            LoginHelper.getUsername());
        return R.ok();
    }

    @SaCheckPermission("quant:collector:view")
    @GetMapping("/alerts")
    public R<List<Map<String, Object>>> alerts(@RequestParam(required = false) Integer limit) {
        return R.ok(runRepository.listAlerts(clamp(limit)));
    }

    @SaCheckPermission("quant:collector:view")
    @GetMapping("/runs")
    public R<List<Map<String, Object>>> runs(@RequestParam(required = false) Integer limit) {
        return R.ok(runRepository.listRuns(clamp(limit)));
    }

    private static int clamp(Integer limit) {
        if (limit == null) {
            return 50;
        }
        return Math.max(1, Math.min(200, limit));
    }

    private static String trimmed(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }
}
