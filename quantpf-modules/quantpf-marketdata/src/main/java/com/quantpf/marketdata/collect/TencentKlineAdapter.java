package com.quantpf.marketdata.collect;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 腾讯 {@code fqkline} 适配器（A 股前复权/后复权补充源）。
 *
 * <p>实测（2026-12-12）：{@code param=sh600000,day,<beg>,<end>,<count>,qfq} 返回
 * {@code data.sh600000.qfqday}，每行为
 * {@code [日期, 开, 收, 高, 低, 成交量(手)]}——注意顺序是「开/收/高/低」，
 * 与常见的 OHLC 顺序不同，必须按位取值，否则高低会互换。</p>
 *
 * <p>单位：成交量是**手**，A 股落库按股，故需 ×100（与东财 A 股口径一致，与新浪不同）。</p>
 *
 * <p>复权：{@code qfq} 前复权 / {@code hfq} 后复权 / 空 不复权；落库 {@code adjust_flag}
 * 按请求口径标注，不得标错。</p>
 */
@Component
public class TencentKlineAdapter {

    /** 复权口径。 */
    public enum Fq {
        /** 不复权。 */
        NONE("", "none", "none"),
        /** 前复权。 */
        QFQ("qfq", "qfq", "qfq"),
        /** 后复权。 */
        HFQ("hfq", "hfq", "hfq");

        private final String param;
        private final String key;
        private final String adjustFlag;

        Fq(String param, String key, String adjustFlag) {
            this.param = param;
            this.key = key;
            this.adjustFlag = adjustFlag;
        }

        public String param() {
            return param;
        }

        /** 响应里的数据数组键名（不含 day 后缀）。 */
        public String key() {
            return key;
        }

        public String adjustFlag() {
            return adjustFlag;
        }

        /** 由落库 adjust_flag 反查口径。 */
        public static Fq ofAdjustFlag(String flag) {
            if (flag == null) {
                return NONE;
            }
            return switch (flag.trim().toLowerCase()) {
                case "qfq" -> QFQ;
                case "hfq" -> HFQ;
                default -> NONE;
            };
        }
    }

    /** 一次抓取的产物。 */
    public record FetchOutcome(String url, String raw, ParsedTencent parsed) {
    }

    /** 解析结果。 */
    public record ParsedTencent(List<EastmoneyKlineAdapter.CanonicalBar> bars,
                                List<EastmoneyKlineAdapter.CanonicalBar> futureBars) {
    }

    private static final DateTimeFormatter YMD_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final TencentProperties props;
    private final Supplier<LocalDate> todayProvider;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    public TencentKlineAdapter(TencentProperties props) {
        this(props, () -> LocalDate.now(ZoneId.of("Asia/Shanghai")));
    }

    /** 测试用：可注入「今天」以稳定断言未来行隔离。 */
    public TencentKlineAdapter(TencentProperties props, Supplier<LocalDate> todayProvider) {
        this.props = props;
        this.todayProvider = todayProvider;
    }

    /** 组装请求 URL。 */
    public String buildUrl(String symbol, String begDate, String endDate, int count, Fq fq) {
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("腾讯 symbol 不能为空（如 sh600000）");
        }
        requireAllowedHost(props.getKlineUrl());
        String beg = toDash(begDate);
        String end = toDash(endDate);
        int n = Math.max(1, Math.min(count <= 0 ? props.getMaxBarsPerRequest() : count,
            props.getMaxBarsPerRequest()));
        return props.getKlineUrl() + "?param=" + symbol + ",day," + beg + "," + end + "," + n
            + "," + fq.param();
    }

    /** 抓取并解析。 */
    public FetchOutcome fetch(String symbol, String begDate, String endDate, int count, Fq fq) {
        if (!props.isEnabled()) {
            throw new IllegalStateException("腾讯补充源未启用（quantpf.marketdata.tencent.enabled=false）");
        }
        String url = buildUrl(symbol, begDate, endDate, count, fq);
        throttle();
        String raw = httpGet(url);
        return new FetchOutcome(url, raw, parse(raw, symbol, fq));
    }

    /** 解析腾讯响应（不联网，可单测）。 */
    public ParsedTencent parse(String raw, String symbol, Fq fq) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("腾讯响应为空");
        }
        JsonNode root = json.readTree(raw);
        JsonNode dataNode = root.path("data").path(symbol);
        if (dataNode.isMissingNode() || dataNode.isNull()) {
            throw new IllegalStateException("腾讯响应缺少 data." + symbol + "（代码可能不存在或已停牌）");
        }
        // 优先取带复权前缀的键；腾讯在不复权时键名就是 day
        String wanted = fq == Fq.NONE ? "day" : fq.key() + "day";
        JsonNode arr = dataNode.path(wanted);
        if (arr.isMissingNode() || !arr.isArray()) {
            arr = dataNode.path("day");
        }
        if (!arr.isArray() || arr.isEmpty()) {
            throw new IllegalStateException("腾讯响应无 K 线数据（symbol=" + symbol + "，fq=" + fq.key() + "）");
        }
        LocalDate today = todayProvider.get();
        List<EastmoneyKlineAdapter.CanonicalBar> bars = new ArrayList<>(arr.size());
        List<EastmoneyKlineAdapter.CanonicalBar> future = new ArrayList<>();
        for (JsonNode row : arr) {
            if (!row.isArray() || row.size() < 6) {
                continue;
            }
            LocalDate date = LocalDate.parse(row.get(0).asString(""), YMD_DASH);
            // 位置：0=日期 1=开 2=收 3=高 4=低 5=成交量(手)
            EastmoneyKlineAdapter.CanonicalBar bar = new EastmoneyKlineAdapter.CanonicalBar(
                date,
                dec(row.get(1)), dec(row.get(2)), dec(row.get(3)), dec(row.get(4)),
                dec(row.get(5)),
                null,   // 腾讯 fqkline 不返回成交额
                null);  // 不返回换手率
            if (date.isAfter(today)) {
                future.add(bar);
            } else {
                bars.add(bar);
            }
        }
        return new ParsedTencent(bars, future);
    }

    private static BigDecimal dec(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        String s = node.asString("").trim();
        if (s.isEmpty() || "-".equals(s)) {
            return null;
        }
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private void throttle() {
        long interval = Math.max(0L, props.getMinIntervalMs());
        long wait = props.getLastRequestAt() + interval - System.currentTimeMillis();
        if (wait > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("限速等待被中断", ex);
            }
        }
        props.setLastRequestAt(System.currentTimeMillis());
    }

    private String httpGet(String url) {
        try (HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(props.getConnectTimeoutMs())).build()) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(props.getReadTimeoutMs()))
                .header("User-Agent", "Mozilla/5.0 (compatible; QuantPF-collector)")
                .header("Referer", "https://gu.qq.com/")
                .GET().build();
            HttpResponse<String> response = client.send(request,
                HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("腾讯 HTTP " + response.statusCode());
            }
            String body = response.body();
            if (body == null || body.isBlank()) {
                throw new IllegalStateException("腾讯响应体为空");
            }
            if (body.length() > props.getMaxRawChars()) {
                throw new IllegalStateException("腾讯响应超长(" + body.length() + ")，已拒绝");
            }
            return body;
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("腾讯请求失败：" + ex.getClass().getSimpleName(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("腾讯请求被中断", ex);
        }
    }

    /** host 白名单校验：只允许配置中列出的域名后缀。 */
    void requireAllowedHost(String url) {
        String host;
        try {
            host = URI.create(url).getHost();
        } catch (RuntimeException ex) {
            throw new IllegalStateException("腾讯 URL 非法：" + url, ex);
        }
        if (host == null) {
            throw new IllegalStateException("腾讯 URL 缺少 host：" + url);
        }
        for (String suffix : props.getAllowedHostSuffixes()) {
            if (suffix != null && !suffix.isBlank() && host.toLowerCase().endsWith(suffix.toLowerCase())) {
                return;
            }
        }
        throw new IllegalStateException("腾讯 URL host 不在白名单：" + host);
    }

    /** yyyyMMdd → yyyy-MM-dd；已是横线格式则原样返回。 */
    public static String toDash(String ymd) {
        if (ymd == null || ymd.isBlank()) {
            throw new IllegalArgumentException("日期不能为空");
        }
        String v = ymd.trim();
        if (v.contains("-")) {
            return v;
        }
        if (v.length() != 8) {
            throw new IllegalArgumentException("日期格式应为 yyyyMMdd：" + ymd);
        }
        return v.substring(0, 4) + "-" + v.substring(4, 6) + "-" + v.substring(6, 8);
    }
}
