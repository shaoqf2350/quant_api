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
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 新浪「按单合约」期货日线适配器——用于交易所官网不可用时的加权合成兜底。
 *
 * <p><b>为什么需要它</b>：大商所官网反爬（412/超时），东财 {@code RPT_FUTU_INDEX}
 * 只保留近期数据，导致豆粕(M)加权历史取不到合约级数据。但实测发现
 * 新浪的 {@code InnerFuturesNewService.getDailyKLine} 支持<b>单个合约代码</b>
 * （如 {@code M2701}），返回 {@code d/o/h/l/c/v/p}（含持仓量 p）。</p>
 *
 * <p><b>与交易所逐日快照的对比</b>：</p>
 * <ul>
 *   <li>交易所：每交易日 1 次请求，700 天 = 700 次，每次含全合约；</li>
 *   <li>新浪单合约：每合约 1 次请求，约 40~60 个合约即可覆盖 5 年全部历史，
 *       然后本地按日期做横截面 —— 请求数少一个数量级。</li>
 * </ul>
 *
 * <p><b>重要约束</b>：新浪主连 {@code M0} 不是真实合约，必须排除；
 * 本适配器只枚举「品种+YYMM」形式的真实合约。</p>
 */
@Component
public class SinaContractAdapter {

    /** 一次解析出的单合约日线点。 */
    public record ContractBar(String contract, LocalDate tradeDate, BigDecimal open, BigDecimal high,
                              BigDecimal low, BigDecimal close, BigDecimal volume, BigDecimal openInterest) {
    }

    /** 抓取结果。 */
    public record FetchOutcome(String product, int probedContracts, int usableContracts,
                               List<ContractBar> bars, List<String> contracts) {
    }

    private static final Pattern ROWS = Pattern.compile("\\((\\[.*\\])\\)", Pattern.DOTALL);
    private static final DateTimeFormatter YMD_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final SinaProperties props;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    public SinaContractAdapter(SinaProperties props) {
        this.props = props;
    }

    /**
     * 枚举某品种在给定年份范围内的全部候选合约并抓取。
     *
     * @param product   品种代码（如 M）
     * @param fromYear  起始年（含）
     * @param toYear    结束年（含）
     */
    public FetchOutcome fetchProductContracts(String product, int fromYear, int toYear) {
        if (product == null || product.isBlank()) {
            throw new IllegalArgumentException("品种代码不能为空");
        }
        if (!props.isEnabled()) {
            throw new IllegalStateException("新浪数据源未启用（quantpf.marketdata.sina.enabled=false）");
        }
        String p = product.trim().toUpperCase();
        int probed = 0;
        List<ContractBar> all = new ArrayList<>();
        List<String> usable = new ArrayList<>();
        for (int y = fromYear; y <= toYear; y++) {
            for (int m = 1; m <= 12; m++) {
                String contract = p + String.format("%02d%02d", y % 100, m);
                probed++;
                List<ContractBar> series = fetchContract(contract);
                if (!series.isEmpty()) {
                    all.addAll(series);
                    usable.add(contract);
                }
            }
        }
        if (all.isEmpty()) {
            throw new IllegalStateException("新浪未返回品种 " + p + " 的任何合约日线（"
                + fromYear + "~" + toYear + "）");
        }
        return new FetchOutcome(p, probed, usable.size(), all, usable);
    }

    /** 抓单个合约的完整日线序列（失败返回空列表，不抛异常——枚举过程中大量合约不存在是正常的）。 */
    public List<ContractBar> fetchContract(String contract) {
        String url = props.getFuturesDailyUrl() + "?symbol=" + contract;
        requireAllowedHost(url);
        String raw;
        try {
            raw = httpGet(url);
        } catch (RuntimeException ex) {
            return List.of();
        }
        return parseContract(raw, contract);
    }

    /** 解析单合约 JSONP（不联网，可单测）。 */
    public List<ContractBar> parseContract(String raw, String contract) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        // 合约不存在时新浪返回 var _x=(null)
        Matcher m = ROWS.matcher(raw);
        if (!m.find()) {
            return List.of();
        }
        JsonNode arr = json.readTree(m.group(1));
        if (!arr.isArray()) {
            return List.of();
        }
        List<ContractBar> out = new ArrayList<>(arr.size());
        for (JsonNode n : arr) {
            String d = n.path("d").asString("");
            if (d.isEmpty()) {
                continue;
            }
            out.add(new ContractBar(contract, LocalDate.parse(d, YMD_DASH),
                dec(n, "o"), dec(n, "h"), dec(n, "l"), dec(n, "c"),
                dec(n, "v"), dec(n, "p")));
        }
        return out;
    }

    /**
     * 把「合约行」转成「日期 → 合约行情列表」的横截面，直接喂给
     * {@link WeightedIndexCalculator}。
     *
     * <p>只保留同时具备收盘价与正持仓量的点：加权需要持仓量作权重，
     * 缺持仓的点无法定权，按缺失处理而不是用 0 代替。</p>
     */
    public Map<LocalDate, List<ExchangeDailyAdapter.ContractQuote>> toCrossSections(FetchOutcome outcome) {
        Map<LocalDate, List<ExchangeDailyAdapter.ContractQuote>> byDate = new LinkedHashMap<>();
        for (ContractBar b : outcome.bars()) {
            if (b.close() == null || b.open() == null || b.high() == null || b.low() == null) {
                continue;
            }
            if (b.openInterest() == null || b.openInterest().compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }
            byDate.computeIfAbsent(b.tradeDate(), k -> new ArrayList<>())
                .add(new ExchangeDailyAdapter.ContractQuote(outcome.product(), b.contract(),
                    ExchangeDailyAdapter.Venue.DCE, b.open(), b.high(), b.low(), b.close(),
                    null, b.volume(), b.openInterest(), null));
        }
        return byDate;
    }

    private static BigDecimal dec(JsonNode n, String field) {
        JsonNode v = n.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        String s = v.asString("").trim();
        if (s.isEmpty() || "-".equals(s)) {
            return null;
        }
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String httpGet(String url) {
        try (HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(props.getConnectTimeoutSeconds())).build()) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(props.getReadTimeoutSeconds()))
                .header("User-Agent", "Mozilla/5.0 (compatible; QuantPF-collector)")
                .header("Referer", "https://finance.sina.com.cn/")
                .GET().build();
            HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("新浪 HTTP " + response.statusCode());
            }
            // 新浪期货 JSONP 是 GBK 编码
            String body = new String(response.body(), java.nio.charset.Charset.forName("GBK"));
            if (body.length() > props.getMaxRawChars()) {
                throw new IllegalStateException("新浪响应超长(" + body.length() + ")，已拒绝");
            }
            return body;
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("新浪请求失败：" + ex.getClass().getSimpleName(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("新浪请求被中断", ex);
        }
    }

    void requireAllowedHost(String url) {
        String host;
        try {
            host = URI.create(url).getHost();
        } catch (RuntimeException ex) {
            throw new IllegalStateException("新浪 URL 非法：" + url, ex);
        }
        if (host == null) {
            throw new IllegalStateException("新浪 URL 缺少 host");
        }
        for (String suffix : List.of("sina.com.cn", "sina.cn")) {
            if (host.toLowerCase().endsWith(suffix)) {
                return;
            }
        }
        throw new IllegalStateException("新浪 URL host 不在白名单：" + host);
    }
}
