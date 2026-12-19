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

/**
 * 交易所官网日行情适配器：为「加权线(8888)按持仓量合成」提供**全成分合约**原始数据。
 *
 * <p>实测格式（2026-12-12）：</p>
 * <ul>
 *   <li><b>上期所/能源中心</b> {@code kxYYYYMMdd.dat}：JSON，
 *       {@code o_curinstrument[]} 每项含 {@code PRODUCTGROUPID}(品种如 cu)、
 *       {@code DELIVERYMONTH}(2612)、{@code OPENPRICE/HIGHESTPRICE/LOWESTPRICE/CLOSEPRICE}、
 *       {@code VOLUME}(手)、{@code OPENINTEREST}(持仓)、{@code TURNOVER}(成交额万元)、
 *       {@code SETTLEMENTPRICE}(结算价)。实测量级：单日 333 个合约。</li>
 *   <li><b>郑商所</b> {@code FutureDataDaily.txt}：{@code |} 分隔定宽文本，首行为标题、
 *       第二行为表头，其后每行一个合约。列序：
 *       0 合约代码(AP701)、1 昨结算、2 今开盘、3 最高价、4 最低价、5 今收盘、6 今结算、
 *       7 涨跌1、8 涨跌2、9 成交量(手)、10 持仓量、11 增减量、12 成交额(万元)、13 交割结算价。
 *       数字带千分位逗号，必须清洗（否则 BigDecimal 解析直接报错）。</li>
 * </ul>
 *
 * <p><b>不做的事</b>：本适配器只负责「取回并解析成合约级行」，不计算加权。
 * 加权合成在 {@link WeightedIndexService}，两者分离便于独立测试与替换数据源。</p>
 */
@Component
public class ExchangeDailyAdapter {

    /** 交易所。 */
    public enum Venue {
        /** 上海期货交易所。 */
        SHFE,
        /** 上海国际能源交易中心（沿用上期所站点结构）。 */
        INE,
        /** 郑州商品交易所。 */
        CZCE,
        /** 大连商品交易所（当前反爬 412，未启用）。 */
        DCE
    }

    /**
     * 单个合约的日行情。
     *
     * @param product    品种代码（大写，如 RB/AU/FG）
     * @param contract   合约代码（如 RB2701 / AP701）
     * @param venue      交易所
     * @param open       开盘价
     * @param high       最高价
     * @param low        最低价
     * @param close      收盘价
     * @param settlement 结算价
     * @param volume     成交量（手）
     * @param openInterest 持仓量（手）
     * @param turnover   成交额（万元，交易所原口径）
     */
    public record ContractQuote(String product, String contract, Venue venue, BigDecimal open,
                                BigDecimal high, BigDecimal low, BigDecimal close,
                                BigDecimal settlement, BigDecimal volume, BigDecimal openInterest,
                                BigDecimal turnover) {
    }

    /** 一次抓取的结果。 */
    public record FetchOutcome(String url, String raw, LocalDate tradeDate,
                               List<ContractQuote> quotes, int skippedRows) {
    }

    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final ExchangeProperties props;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    public ExchangeDailyAdapter(ExchangeProperties props) {
        this.props = props;
    }

    /** 按交易所与交易日抓取全合约日行情。 */
    public FetchOutcome fetch(Venue venue, LocalDate date) {
        if (!props.isEnabled()) {
            throw new IllegalStateException("交易所数据源未启用（quantpf.marketdata.exchange.enabled=false）");
        }
        String ymd = date.format(YMD);
        String url = switch (venue) {
            case SHFE, INE -> props.getShfeDailyUrl().replace("{date}", ymd);
            case CZCE -> props.getCzceDailyUrl()
                .replace("{yyyy}", String.valueOf(date.getYear())).replace("{date}", ymd);
            // 大商所官网 412 反爬（实测无法绕过），改由东财 datacenter 兜底：
            // 同一报表覆盖全部交易所全合约（实测单日 3913 合约/8 页），按品种本地筛选。
            case DCE -> props.getEastmoneyFutuReportUrl()
                .replace("{date}", date.format(DateTimeFormatter.ISO_LOCAL_DATE)).replace("{page}", "1");
        };
        requireAllowedHost(url);
        throttle();
        if (venue == Venue.DCE) {
            return fetchViaEastmoney(date);
        }
        String raw = httpGet(url);
        List<ContractQuote> quotes = switch (venue) {
            case SHFE, INE -> parseShfe(raw, venue);
            case CZCE -> parseCzce(raw, venue);
            case DCE -> List.of();
        };
        return new FetchOutcome(url, raw, date, quotes, 0);
    }

    /**
     * 经东财 datacenter 抓取单日全市场合约（大商所兜底）。
     *
     * <p>分页取全（实测 2026-12-11 共 3913 合约、8 页 × 500）。
     * 字段映射：{@code SECUCODE}=M2701.DCE、{@code KPJ} 开盘、{@code ZGJ} 最高、
     * {@code ZDJ} 最低、{@code SPJ} 收盘、{@code CJL} 成交量、{@code CCL} 持仓量。
     * 东财不返回结算价与成交额，故这两项为 NULL（不填 0）。</p>
     */
    private FetchOutcome fetchViaEastmoney(LocalDate date) {
        String isoDate = date.format(DateTimeFormatter.ISO_LOCAL_DATE);
        List<ContractQuote> all = new ArrayList<>();
        StringBuilder rawAll = new StringBuilder();
        String firstUrl = null;
        for (int page = 1; page <= 12; page++) {
            String url = props.getEastmoneyFutuReportUrl()
                .replace("{date}", isoDate).replace("{page}", String.valueOf(page));
            if (firstUrl == null) {
                firstUrl = url;
            }
            requireAllowedHost(url);
            throttle();
            String raw = httpGet(url);
            rawAll.append(raw);
            List<ContractQuote> batch = parseEastmoney(raw);
            if (batch.isEmpty()) {
                break;
            }
            all.addAll(batch);
        }
        if (all.isEmpty()) {
            throw new IllegalStateException("东财兜底无合约数据（" + isoDate + "，可能非交易日）");
        }
        return new FetchOutcome(firstUrl, rawAll.toString(), date, all, 0);
    }

    /** 解析东财 datacenter 单页（不联网，可单测）。 */
    public List<ContractQuote> parseEastmoney(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        JsonNode root = json.readTree(raw);
        JsonNode arr = root.path("result").path("data");
        if (!arr.isArray() || arr.isEmpty()) {
            return List.of();
        }
        List<ContractQuote> out = new ArrayList<>(arr.size());
        for (JsonNode n : arr) {
            String secucode = text(n, "SECUCODE");
            if (secucode == null || secucode.isBlank() || !secucode.contains(".")) {
                continue;
            }
            int dot = secucode.lastIndexOf('.');
            String contract = secucode.substring(0, dot).trim().toUpperCase();
            String exch = secucode.substring(dot + 1).trim().toUpperCase();
            Venue venue = switch (exch) {
                case "DCE" -> Venue.DCE;
                case "SHF" -> Venue.SHFE;
                case "CFX" -> Venue.SHFE;
                default -> null;
            };
            if (venue == null) {
                continue;
            }
            String product = productOfContract(contract);
            if (product == null) {
                continue;
            }
            out.add(new ContractQuote(product, contract, venue,
                dec(n, "KPJ"), dec(n, "ZGJ"), dec(n, "ZDJ"), dec(n, "SPJ"),
                null, // 东财不返回结算价
                dec(n, "CJL"), dec(n, "CCL"),
                null)); // 东财不返回成交额
        }
        return out;
    }

    /**
     * 从合约代码解析品种，并**拒绝非真实合约**（主连/指数/加权）。
     *
     * <p>为什么必须拒绝：实测东财报表里同时存在 {@code M0.DCE}（豆粕主连）与
     * {@code M2701.DCE}（真实合约）。若把 {@code M0} 当作品种 M 的合约参与加权，
     * 会让加权收盘从 3007.4990 变成 3034.4918（实测偏差 1.88%），
     * 因为 M0 是主力连续序列、不是某一张合约。
     * 规则：真实合约必须是「1~3 个字母 + 3~4 位数字」（M2701 / RB2701 / AP701），
     * 而 {@code M0}、{@code RB0}、{@code IF} 这类不带月份的一律排除。</p>
     *
     * @return 品种代码；非真实合约或格式非法时返回 null
     */
    public static String productOfContract(String contract) {
        if (contract == null || contract.isEmpty()) {
            return null;
        }
        int i = 0;
        while (i < contract.length() && Character.isLetter(contract.charAt(i))) {
            i++;
        }
        // 必须有月份数字部分，且长度合理——借此排除主连(M0)、连续(IFL)等非真实合约
        if (i == 0 || i > 3) {
            return null;
        }
        String digits = contract.substring(i);
        if (!digits.matches("\\d{3,4}")) {
            return null;
        }
        return contract.substring(0, i).toUpperCase();
    }

    /** 解析上期所 JSON（不联网，可单测）。 */
    public List<ContractQuote> parseShfe(String raw, Venue venue) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("上期所响应为空");
        }
        JsonNode root = json.readTree(raw);
        JsonNode arr = root.path("o_curinstrument");
        if (!arr.isArray() || arr.isEmpty()) {
            // 非交易日/未发布时官方返回空数组，明确报错而不是静默当 0
            throw new IllegalStateException("上期所响应无合约数据（可能非交易日或尚未发布）");
        }
        List<ContractQuote> out = new ArrayList<>(arr.size());
        for (JsonNode n : arr) {
            String group = text(n, "PRODUCTGROUPID");
            String month = text(n, "DELIVERYMONTH");
            if (group == null || group.isBlank() || month == null || month.isBlank()) {
                continue;
            }
            // 上期所的 PRODUCTGROUPID 是小写（cu/rb/au），统一转大写与本地品种编码对齐
            String product = group.trim().toUpperCase();
            out.add(new ContractQuote(product, product + month.trim(), venue,
                dec(n, "OPENPRICE"), dec(n, "HIGHESTPRICE"), dec(n, "LOWESTPRICE"),
                dec(n, "CLOSEPRICE"), dec(n, "SETTLEMENTPRICE"),
                dec(n, "VOLUME"), dec(n, "OPENINTEREST"), dec(n, "TURNOVER")));
        }
        if (out.isEmpty()) {
            throw new IllegalStateException("上期所响应无有效合约行");
        }
        return out;
    }

    /** 解析郑商所定宽文本（不联网，可单测）。 */
    public List<ContractQuote> parseCzce(String raw, Venue venue) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("郑商所响应为空");
        }
        List<ContractQuote> out = new ArrayList<>();
        String[] lines = raw.split("\\r?\\n");
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            // 跳过标题行、表头行、小计/合计行
            if (line.contains("每日行情") || line.contains("合约代码|") || line.startsWith("小计")
                || line.startsWith("合计") || line.contains("总计")) {
                continue;
            }
            String[] cols = line.split("\\|", -1);
            if (cols.length < 11) {
                continue;
            }
            String contract = cols[0] == null ? "" : cols[0].trim();
            if (contract.isEmpty() || !contract.matches("[A-Za-z]{1,3}\\d{3,4}")) {
                continue;
            }
            String product = productOfCzce(contract);
            if (product == null) {
                continue;
            }
            out.add(new ContractQuote(product, contract.toUpperCase(), venue,
                num(cols[2]), num(cols[3]), num(cols[4]), num(cols[5]), num(cols[6]),
                num(cols[9]), num(cols[10]), num(cols[12])));
        }
        if (out.isEmpty()) {
            throw new IllegalStateException("郑商所响应无有效合约行（可能非交易日或格式变更）");
        }
        return out;
    }

    /**
     * 从郑商所合约代码解析品种：字母前缀即品种（AP701 → AP）。
     *
     * <p>与 {@link #productOfContract(String)} 同样拒绝非真实合约：
     * 必须有 3~4 位月份数字，避免把指数/连续代码混进加权。</p>
     *
     * <p>注意郑商所部分品种为 2~3 字母（AP/CF/FG/MA/SA/UR/SM/SF/TA/CY/OI/PF/PK/RS/RM/RI/
     * WH/JR/LR/PM），统一取开头连续字母。</p>
     */
    public static String productOfCzce(String contract) {
        if (contract == null || contract.isEmpty()) {
            return null;
        }
        int i = 0;
        while (i < contract.length() && Character.isLetter(contract.charAt(i))) {
            i++;
        }
        if (i == 0 || i > 3) {
            return null;
        }
        String digits = contract.substring(i);
        if (!digits.matches("\\d{3,4}")) {
            return null;
        }
        return contract.substring(0, i).toUpperCase();
    }

    /** 清洗带千分位逗号的数字并转 BigDecimal；空/非法返回 null。 */
    static BigDecimal num(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().replace(",", "").replace("\u00a0", "");
        if (s.isEmpty() || "-".equals(s) || "--".equals(s)) {
            return null;
        }
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asString("");
    }

    private static BigDecimal dec(JsonNode n, String field) {
        JsonNode v = n.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        if (v.isNumber()) {
            return v.decimalValue();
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

    /** 把合约级行情按品种归组（加权合成输入）。 */
    public static Map<String, List<ContractQuote>> groupByProduct(List<ContractQuote> quotes) {
        Map<String, List<ContractQuote>> out = new LinkedHashMap<>();
        for (ContractQuote q : quotes) {
            out.computeIfAbsent(q.product(), k -> new ArrayList<>()).add(q);
        }
        return out;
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
                .GET().build();
            HttpResponse<String> response = client.send(request,
                HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("交易所 HTTP " + response.statusCode() + "（" + url + "）");
            }
            String body = response.body();
            if (body == null || body.isBlank()) {
                throw new IllegalStateException("交易所响应体为空（" + url + "）");
            }
            if (body.length() > props.getMaxRawChars()) {
                throw new IllegalStateException("交易所响应超长(" + body.length() + ")，已拒绝");
            }
            return body;
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("交易所请求失败：" + ex.getClass().getSimpleName(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("交易所请求被中断", ex);
        }
    }

    void requireAllowedHost(String url) {
        String host;
        try {
            host = URI.create(url).getHost();
        } catch (RuntimeException ex) {
            throw new IllegalStateException("交易所 URL 非法：" + url, ex);
        }
        if (host == null) {
            throw new IllegalStateException("交易所 URL 缺少 host：" + url);
        }
        for (String suffix : props.getAllowedHostSuffixes()) {
            if (suffix != null && !suffix.isBlank() && host.toLowerCase().endsWith(suffix.toLowerCase())) {
                return;
            }
        }
        throw new IllegalStateException("交易所 URL host 不在白名单：" + host);
    }
}
