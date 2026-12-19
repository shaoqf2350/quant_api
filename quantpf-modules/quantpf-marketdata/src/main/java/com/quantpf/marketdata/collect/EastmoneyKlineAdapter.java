package com.quantpf.marketdata.collect;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 东方财富历史 K 线采集适配器（薄链路第一批，《过渡期免费数据源接入方案_详细设计》§3.2/§3.3）。
 *
 * <p>职责：构造并调用 push2his K 线接口、按最低间隔限速、解析 klines CSV 行为标准 Bar。
 * 不写业务表；来源/周期/复权语义由调用方（{@link KlineCollectionService}）登记。
 * 字段顺序按用户实测样例：date, open, close, high, low, volume, amount, 振幅, 涨跌幅, 涨跌额, 换手率。</p>
 *
 * <p>已知异常口径：该接口可能返回晚于当前日期的 K 线（用户样例 2026-12-12 查询出现 2026-12-14），
 * 解析时按 Asia/Shanghai 当日判定为「未来行」，交由调用方隔离计数，不入库。</p>
 *
 * <p>测试边界：HTTP 拉取方法（{@link #fetchKlines}）不做单测（默认测试不联网）；
 * 单测覆盖 {@link #buildKlineUrl}、{@link #parse(String)}、限速间隔与未来日期判定。</p>
 */
@Component
public class EastmoneyKlineAdapter {

    private static final Logger LOG = LoggerFactory.getLogger(EastmoneyKlineAdapter.class);

    /** 东财 fields2 固定取 11 列（用户实测样例口径）。 */
    static final String FIELDS2 = "f51,f52,f53,f54,f55,f56,f57,f58,f59,f60,f61";

    private final EastmoneyProperties props;
    private final JsonMapper json = JsonMapper.builder().build();
    private final AtomicLong lastRequestAtMs = new AtomicLong(0L);
    private final Supplier<LocalDate> todayProvider;
    private final HttpClient http;

    /** 标准化 K 线（来源原值；单位换算归调用方）。 */
    public record CanonicalBar(LocalDate tradeDate, BigDecimal open, BigDecimal close, BigDecimal high,
                               BigDecimal low, BigDecimal volume, BigDecimal amount, BigDecimal turnoverRate) {
    }

    /** 解析结果：有效行 + 未来行（隔离计数用）。 */
    public record ParsedKlines(List<CanonicalBar> bars, List<CanonicalBar> futureBars) {
    }

    /** 一次拉取的完整产物。 */
    public record FetchOutcome(String url, String raw, ParsedKlines parsed) {
    }

    /** 东财 klt 与系统 timeframe 映射（用户已实测 101/102/103）。 */
    public enum Klt {
        DAY("101"), WEEK("102"), MONTH("103");

        private final String code;

        Klt(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }

        public static Klt ofTimeframe(String timeframe) {
            for (Klt k : values()) {
                if (k.name().equals(timeframe)) {
                    return k;
                }
            }
            throw new IllegalArgumentException("不支持的周期：" + timeframe + "（仅 DAY/WEEK/MONTH）");
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    public EastmoneyKlineAdapter(EastmoneyProperties props) {
        this(props, () -> LocalDate.now(ZoneId.of("Asia/Shanghai")));
    }

    /**
     * 注入「今日」判定基准的构造器（未来行隔离的确定性测试用途；生产请用单参构造器）。
     */
    public EastmoneyKlineAdapter(EastmoneyProperties props, Supplier<LocalDate> todayProvider) {
        this.props = props;
        this.todayProvider = todayProvider;
        this.http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(props.getConnectTimeoutSeconds()))
            .build();
    }

    /** 组装 K 线请求 URL（secid 显式传入，不在代码内猜测市场号映射）。 */
    public String buildKlineUrl(String secid, Klt klt, int fqt, String begDate, String endDate) {
        String base = props.getKlineUrl();
        String host = URI.create(base).getHost();
        if (host == null || !(host.equals("eastmoney.com") || host.endsWith(".eastmoney.com"))) {
            throw new IllegalStateException("东财接口地址非法（host 必须为 *.eastmoney.com）：" + host);
        }
        return base + "?secid=" + URLEncoder.encode(secid, StandardCharsets.UTF_8)
            + "&fields1=f1,f2,f3,f4,f5,f6&fields2=" + FIELDS2
            + "&klt=" + klt.code() + "&fqt=" + fqt
            + "&beg=" + begDate + "&end=" + endDate;
    }

    /**
     * 拉取并解析一个日期窗口的 K 线（同步一次请求）。
     * {@code enabled=false} 时直接失败（不静默降级为空数据）。
     */
    public FetchOutcome fetchKlines(String secid, Klt klt, int fqt, String begDate, String endDate) {
        if (!props.isEnabled()) {
            throw new IllegalStateException("东财采集未启用（quantpf.marketdata.eastmoney.enabled=false）");
        }
        throttle();
        String url = buildKlineUrl(secid, klt, fqt, begDate, endDate);
        LOG.info("东财K线采集开始 secid={} klt={} fqt={} beg={} end={}", secid, klt.code(), fqt, begDate, endDate);
        String raw = doFetch(url);
        if (raw.length() > props.getMaxRawChars()) {
            throw new IllegalStateException("东财响应超长（" + raw.length() + " 字符），请缩小日期窗口后分段采集");
        }
        ParsedKlines parsed = parse(raw);
        LOG.info("东财K线采集完成 secid={} bars={} futureRejected={}",
            secid, parsed.bars().size(), parsed.futureBars().size());
        return new FetchOutcome(url, raw, parsed);
    }

    private String doFetch(String url) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(props.getReadTimeoutSeconds()))
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) QuantPF-Collector/1.0")
            .header("Referer", "https://quote.eastmoney.com/")
            .GET().build();
        try {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("EASTMONEY HTTP " + response.statusCode());
            }
            return new String(response.body(), StandardCharsets.UTF_8);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("东财接口不可达：" + ex.getClass().getSimpleName(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("东财采集被中断", ex);
        }
    }

    private void throttle() {
        long interval = Math.max(0L, props.getMinIntervalMs());
        if (interval == 0L) {
            return;
        }
        long now = System.currentTimeMillis();
        long wait = lastRequestAtMs.get() + interval - now;
        if (wait > 0L) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("东财采集限速等待被中断", ex);
            }
        }
        lastRequestAtMs.set(System.currentTimeMillis());
    }

    /**
     * 解析 klines CSV（date,open,close,high,low,volume,amount,振幅,涨跌幅,涨跌额,换手率）。
     * 未来行（晚于 Asia/Shanghai 今天）不入有效列表，单独返回隔离计数。
     */
    public ParsedKlines parse(String raw) {
        JsonNode root = json.readTree(raw);
        JsonNode data = root.path("data");
        if (data.isMissingNode() || data.isNull()) {
            throw new IllegalStateException("东财返回无 data 节点（接口结构可能已变化）");
        }
        JsonNode klines = data.path("klines");
        List<CanonicalBar> bars = new ArrayList<>();
        List<CanonicalBar> futureBars = new ArrayList<>();
        if (klines.isMissingNode() || klines.isNull()) {
            return new ParsedKlines(bars, futureBars);
        }
        LocalDate today = todayProvider.get();
        for (int i = 0; i < klines.size(); i++) {
            String line = klines.get(i).asString("");
            String[] cols = line.split(",", -1);
            if (cols.length < 7) {
                throw new IllegalStateException("东财 klines 行列数不足（期望>=7，实际 " + cols.length + "）：" + line);
            }
            CanonicalBar bar = new CanonicalBar(
                LocalDate.parse(cols[0]),
                decimal(cols[1]), decimal(cols[2]), decimal(cols[3]), decimal(cols[4]),
                decimal(cols[5]), decimal(cols[6]),
                cols.length > 10 ? decimal(cols[10]) : null);
            if (bar.tradeDate().isAfter(today)) {
                futureBars.add(bar);
            } else {
                bars.add(bar);
            }
        }
        return new ParsedKlines(bars, futureBars);
    }

    private static BigDecimal decimal(String value) {
        if (value == null || value.isBlank() || "-".equals(value.trim())) {
            return null;
        }
        return new BigDecimal(value.trim());
    }
}
