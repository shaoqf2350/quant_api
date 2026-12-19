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
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 新浪财经日线采集适配器（过渡期薄链路，《过渡期免费数据源接入方案_详细设计》§3.2）。
 *
 * <p>本机 2026-12-12 实测可用的两个端点：</p>
 * <ul>
 *   <li><b>期货日线</b>（JSONP）：{@code symbol} 用「品种代码+0」主连口径，如 {@code RB0}、{@code AU0}、
 *       {@code SC0}、{@code FG0}、{@code SA0}、{@code UR0}、{@code MA0}、{@code M0}。
 *       实测 {@code RB0} 返回 4301 根（2009-03-27 起），字段 {@code d/o/h/l/c/v/p/s}
 *       （日期/开/高/低/收/成交量/持仓量/结算价）。<b>文华风格 {@code RB9999}、加权 {@code RB8888}
 *       返回 {@code null}，新浪不提供加权连续序列。</b></li>
 *   <li><b>A 股日线</b>：{@code symbol=sh600000|sz000333}，{@code scale=240}（日），
 *       {@code datalen} 上限约 1023 根（实测 2022-09 起），字段 {@code day/open/high/low/close/volume}；
 *       <b>无复权因子、无成交额、无换手率</b>，需由调用方按 missing 口径处理。</li>
 * </ul>
 *
 * <p>单位口径（实测）：新浪 A 股 {@code volume} 已是「股」（如浦发 20,026,161），
 * <b>不得</b>像东财（手）那样 ×100；期货 {@code v} 为「手」。</p>
 */
@Component
public class SinaKlineAdapter {

    private static final Logger LOG = LoggerFactory.getLogger(SinaKlineAdapter.class);
    private static final DateTimeFormatter YMD_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final SinaProperties props;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http;
    private final AtomicLong lastRequestAtMs = new AtomicLong(0L);

    /** 数据种类：期货连续日线 / A股日线。 */
    public enum Kind { FUTURE_DAILY, STOCK_DAILY }

    /** 解析结果（统一为东财同构的 CanonicalBar，便于共用落库服务）。 */
    public record ParsedSina(List<EastmoneyKlineAdapter.CanonicalBar> bars,
                             List<EastmoneyKlineAdapter.CanonicalBar> futureBars,
                             List<BigDecimal> openInterest,
                             List<BigDecimal> settlementPrice) {
    }

    public record FetchOutcome(String url, String raw, ParsedSina parsed) {
    }

    public SinaKlineAdapter(SinaProperties props) {
        this.props = props;
        this.http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(props.getConnectTimeoutSeconds()))
            .build();
    }

    /** 构造请求 URL（host 限定 sina 系域名，防 SSRF/配置漂移）。 */
    public String buildUrl(Kind kind, String symbol, String begDate, String endDate, int dataLen) {
        String base = kind == Kind.FUTURE_DAILY ? props.getFuturesDailyUrl() : props.getStockDailyUrl();
        String host = URI.create(base).getHost();
        if (host == null || !(host.endsWith("sina.com.cn") || host.endsWith("sina.cn"))) {
            throw new IllegalStateException("新浪接口地址非法（host 必须为 sina 系域名）：" + host);
        }
        if (kind == Kind.FUTURE_DAILY) {
            return base + "?symbol=" + URLEncoder.encode(symbol, StandardCharsets.UTF_8);
        }
        return base + "?symbol=" + URLEncoder.encode(symbol, StandardCharsets.UTF_8)
            + "&scale=240&ma=no&datalen=" + dataLen;
    }

    /**
     * 拉取并解析（一次请求）。{@code enabled=false} 直接失败，不静默返回空。
     */
    public FetchOutcome fetch(Kind kind, String symbol, String begDate, String endDate, int dataLen) {
        if (!props.isEnabled()) {
            throw new IllegalStateException("新浪采集未启用（quantpf.marketdata.sina.enabled=false）");
        }
        throttle();
        String url = buildUrl(kind, symbol, begDate, endDate, dataLen);
        LOG.info("新浪日线采集开始 kind={} symbol={} beg={} end={}", kind, symbol, begDate, endDate);
        String raw = doFetch(url);
        if (raw.length() > props.getMaxRawChars()) {
            throw new IllegalStateException("新浪响应超长（" + raw.length() + " 字符），请缩小窗口");
        }
        ParsedSina parsed = kind == Kind.FUTURE_DAILY
            ? parseFutures(raw, today()) : parseStock(raw, today());
        LOG.info("新浪日线采集完成 kind={} symbol={} bars={} futureRejected={}",
            kind, symbol, parsed.bars().size(), parsed.futureBars().size());
        return new FetchOutcome(url, raw, parsed);
    }

    private LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Shanghai"));
    }

    private String doFetch(String url) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(props.getReadTimeoutSeconds()))
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) QtPF-Collector/1.0")
            .header("Referer", "https://finance.sina.com.cn/")
            .GET().build();
        try {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("SINA HTTP " + response.statusCode());
            }
            // 期货 JSONP 实测为 UTF-8（ASCII 数字安全）；A股 JSON 同 UTF-8
            return new String(response.body(), Charset.forName("GBK"));
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("新浪接口不可达：" + ex.getClass().getSimpleName(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("新浪采集被中断", ex);
        }
    }

    private void throttle() {
        long interval = Math.max(0L, props.getMinIntervalMs());
        if (interval == 0L) {
            return;
        }
        long wait = lastRequestAtMs.get() + interval - System.currentTimeMillis();
        if (wait > 0L) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("新浪采集限速等待被中断", ex);
            }
        }
        lastRequestAtMs.set(System.currentTimeMillis());
    }

    /**
     * 解析期货 JSONP：{@code var _x=([{"d":"2009-03-27","o":"3550.000",...,"v":"354590","p":"45548","s":"3561"}])}。
     * {@code null} 表示该 symbol 不受支持（如文华风格 RB9999/RB8888），抛出可识别异常而非静默空。
     */
    public ParsedSina parseFutures(String raw, LocalDate today) {
        int lb = raw.indexOf("=(");
        int rb = raw.lastIndexOf(")");
        if (lb < 0 || rb <= lb) {
            throw new IllegalStateException("新浪期货响应格式非预期（未找到 JSONP 包装）");
        }
        String body = raw.substring(lb + 2, rb).trim();
        if ("null".equals(body) || body.isEmpty()) {
            throw new IllegalStateException("新浪不支持该合约代码（返回 null）：请确认是否为「品种代码+0」主连口径");
        }
        JsonNode arr = json.readTree(body);
        List<EastmoneyKlineAdapter.CanonicalBar> bars = new ArrayList<>();
        List<EastmoneyKlineAdapter.CanonicalBar> futureBars = new ArrayList<>();
        List<BigDecimal> oi = new ArrayList<>();
        List<BigDecimal> settle = new ArrayList<>();
        for (JsonNode node : arr) {
            EastmoneyKlineAdapter.CanonicalBar bar = new EastmoneyKlineAdapter.CanonicalBar(
                LocalDate.parse(node.path("d").asString(""), YMD_DASH),
                dec(node, "o"), dec(node, "c"), dec(node, "h"), dec(node, "l"),
                dec(node, "v"),
                null,          // 新浪期货日线不提供成交额
                null);         // 新浪期货日线不提供换手率
            if (bar.tradeDate().isAfter(today)) {
                futureBars.add(bar);
            } else {
                bars.add(bar);
                oi.add(dec(node, "p"));
                settle.add(dec(node, "s"));
            }
        }
        return new ParsedSina(bars, futureBars, oi, settle);
    }

    /** 解析 A 股日线数组：{@code [{"day":"2022-09-21","open":"7.100",...,"volume":"20026161"},...]}。 */
    public ParsedSina parseStock(String raw, LocalDate today) {
        String body = raw.trim();
        if (body.isEmpty() || "null".equals(body)) {
            throw new IllegalStateException("新浪 A 股日线返回空（代码或市场前缀可能有误，如 sh600000/sz000333）");
        }
        JsonNode arr = json.readTree(body);
        List<EastmoneyKlineAdapter.CanonicalBar> bars = new ArrayList<>();
        List<EastmoneyKlineAdapter.CanonicalBar> futureBars = new ArrayList<>();
        for (JsonNode node : arr) {
            EastmoneyKlineAdapter.CanonicalBar bar = new EastmoneyKlineAdapter.CanonicalBar(
                LocalDate.parse(node.path("day").asString(""), YMD_DASH),
                dec(node, "open"), dec(node, "close"), dec(node, "high"), dec(node, "low"),
                dec(node, "volume"),
                null,   // 新浪 A 股日线无成交额
                null);  // 无换手率
            if (bar.tradeDate().isAfter(today)) {
                futureBars.add(bar);
            } else {
                bars.add(bar);
            }
        }
        return new ParsedSina(bars, futureBars, List.of(), List.of());
    }

    private static BigDecimal dec(JsonNode node, String field) {
        JsonNode v = node.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        String text = v.asString("");
        if (text.isBlank() || "-".equals(text.trim())) {
            return null;
        }
        return new BigDecimal(text.trim());
    }
}
