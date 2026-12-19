package com.quantpf.marketdata.catalog;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.marketdata.collect.ExchangeDailyAdapter;
import com.quantpf.marketdata.collect.ExchangeProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 全期货品种目录发现与登记（P11）。
 *
 * <h3>核心原则：品种清单靠「发现」，不靠「硬编码」</h3>
 * <p>把国内五大交易所的品种写死在代码里，等于给自己埋一颗定时炸弹——
 * 交易所上新品种时没人会记得改代码，而写错的品种又会安静地污染名录。
 * 因此本服务从**交易所官网当日全合约行情**里反推品种：
 * 合约 {@code rb2701} → 品种 {@code RB}，用 {@link ExchangeDailyAdapter#productOfContract}
 * 现成的解析规则，一行业务代码都不用重写。</p>
 *
 * <h3>能发现哪些交易所</h3>
 * <ul>
 *   <li><b>上期所 SHFE / 上期能源 INE</b>：同一个站点结构，JSON 已实测可用；</li>
 *   <li><b>郑商所 CZCE</b>：定宽文本已实测可用（必须 https，http 会 301）；</li>
 *   <li><b>大商所 DCE</b>：官网当前反爬（412），拿不到清单时**如实报错**，不假装成功；</li>
 *   <li><b>中金所 CFFEX</b>：适配器尚未实现，本服务明确告知「未支持」，<b>不臆造数据</b>。</li>
 * </ul>
 *
 * <h3>登记规则（与既有 16 个标的的模式一致）</h3>
 * <p>每个品种登记两个标的：{@code <品种>9999}（主连）与 {@code <品种>8888}（加权）。
 * 名称用「代码 + 主连/加权」而非中文品种名——<b>中文名没有可信来源，不编造</b>，
 * 后续可从合规渠道补齐。{@code tick_size}、{@code listed_date} 同理留 NULL。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FutureProductDiscoveryService {

    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter YMD_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Shanghai");

    /** 主连后缀（9999）。 */
    public static final String SUFFIX_MAIN = "9999";

    /** 加权后缀（8888）。 */
    public static final String SUFFIX_WEIGHTED = "8888";

    /** 未来品种登记时的固定口径（与既有 16 行一致）。 */
    private static final String MARKET_CODE = "CN_FUTURES";
    private static final String ASSET_CLASS = "FUTURES";
    private static final String CURRENCY = "CNY";
    private static final String STATUS_ACTIVE = "ACTIVE";

    private final ExchangeDailyAdapter exchangeAdapter;
    private final ExchangeProperties exchangeProps;
    private final InstrumentMapper instrumentMapper;
    private final JdbcTemplate jdbc;
    private final Snowflake snowflake;

    /**
     * 单个交易所的发现结果。
     *
     * @param venue      交易所
     * @param ok         是否成功取到该所当日行情
     * @param tradedProducts 当日市面在交易的品种（已排序）
     * @param registered 库内已登记的品种
     * @param missing    库内缺失的品种
     * @param note       失败/跳过原因（成功时为 null）
     */
    public record VenueDiscovery(String venue, boolean ok, List<String> tradedProducts,
                                 List<String> registered, List<String> missing, String note) {
    }

    /**
     * 全量发现报告。
     *
     * @param tradeDate 用哪一天的行情做的发现
     * @param venues    各交易所结果
     * @param allMissing 所有交易所合并后的缺失品种（排序去重）
     */
    public record DiscoveryReport(String tradeDate, List<VenueDiscovery> venues,
                                  List<String> allMissing, String adapterNote) {
    }

    /**
     * 登记结果。
     *
     * @param requested 请求登记的品种
     * @param inserted  实际新增标的数
     * @param skipped   已存在而跳过数
     * @param details   逐品种处理明细
     */
    public record RegisterResult(List<String> requested, int inserted, int skipped,
                                 List<String> details) {
    }

    // ------------------------------------------------------------ 纯函数部分

    /**
     * 从当日合约行情提取品种集合（排序去重）。
     *
     * <p>只认 {@link ExchangeDailyAdapter.ContractQuote#product()} 已解析出的品种，
     * 空值一律剔除——宁少不错。</p>
     */
    public static List<String> extractProducts(List<ExchangeDailyAdapter.ContractQuote> quotes) {
        Set<String> set = new TreeSet<>();
        if (quotes != null) {
            for (ExchangeDailyAdapter.ContractQuote q : quotes) {
                if (q == null) {
                    continue;
                }
                String p = q.product();
                if (p == null || p.isBlank()) {
                    continue;
                }
                String code = p.trim().toUpperCase(Locale.ROOT);
                // 只收纯字母品种代码（A/RB/AG/SC…）。实测上期所行情里混有 `SC_TAS`
                // 这类 TAS 指令合约——它不是独立品种，若不过滤会被当成新品种登记进来。
                if (!code.matches("[A-Z]{1,4}")) {
                    continue;
                }
                set.add(code);
            }
        }
        return new ArrayList<>(set);
    }

    /**
     * 从标的代码还原品种：{@code RB9999}/{@code RB8888} → {@code RB}。
     *
     * <p>不是这两种后缀（例如真实月份合约 RB2701）时返回 {@code null}——
     * 品种目录只关心主连与加权，不与具体合约混为一谈。</p>
     */
    public static String productOfSeriesCode(String instrumentCode) {
        if (instrumentCode == null) {
            return null;
        }
        String code = instrumentCode.trim().toUpperCase(Locale.ROOT);
        if (code.endsWith(SUFFIX_MAIN)) {
            return stripSuffix(code, SUFFIX_MAIN);
        }
        if (code.endsWith(SUFFIX_WEIGHTED)) {
            return stripSuffix(code, SUFFIX_WEIGHTED);
        }
        return null;
    }

    private static String stripSuffix(String code, String suffix) {
        String p = code.substring(0, code.length() - suffix.length());
        return p.isEmpty() ? null : p;
    }

    /** 差集：市面有、库内无的品种（排序）。 */
    public static List<String> missingOf(Set<String> traded, Set<String> registered) {
        Set<String> out = new TreeSet<>();
        if (traded != null) {
            for (String p : traded) {
                if (p != null && !p.isBlank() && (registered == null || !registered.contains(p))) {
                    out.add(p);
                }
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * 选一个可用于发现的交易日：优先用请求日，否则从今天往前找最近的周一~周五
     * （法定节假日无数据时交易所会返回空，由调用方如实报错）。
     */
    public static LocalDate resolveDiscoveryDate(LocalDate requested, LocalDate today) {
        LocalDate d = requested != null ? requested : today;
        int guard = 0;
        while ((d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY)
            && guard++ < 7) {
            d = d.minusDays(1);
        }
        return d;
    }

    // ------------------------------------------------------------ 发现

    /**
     * 发现各交易所当日的全部品种，并与库内已登记品种做差集。
     *
     * @param tradeDate yyyyMMdd 或 yyyy-MM-dd，空则取最近工作日
     */
    public DiscoveryReport discover(String tradeDate) {
        LocalDate date = resolveDiscoveryDate(parseDate(tradeDate), LocalDate.now(MARKET_ZONE));
        List<String> registered = registeredProducts();
        Set<String> registeredSet = new LinkedHashSet<>(registered);
        // 已登记品种的归属以库内 exchange_code 为准（人工维护过的事实，优先采信）
        Map<String, String> owner = registeredProductOwners();
        List<VenueDiscovery> venues = new ArrayList<>();
        Set<String> allMissing = new TreeSet<>();

        for (ExchangeDailyAdapter.Venue venue : ExchangeDailyAdapter.Venue.values()) {
            try {
                ExchangeDailyAdapter.FetchOutcome outcome = exchangeAdapter.fetch(venue, date);
                List<String> traded = extractProducts(outcome.quotes());
                // SHFE 与 INE 共用同一份上期所官网数据（JSON 无 EXCHANGEID 字段），
                // 因此按配置把能源中心品种从 SHFE 侧剔除、只让 INE 认领，反之亦然。
                Set<String> ineSet = new LinkedHashSet<>();
                for (String p : exchangeProps.getIneProducts()) {
                    if (p != null) {
                        ineSet.add(p.trim().toUpperCase(Locale.ROOT));
                    }
                }
                List<String> missing = new ArrayList<>();
                for (String p : traded) {
                    if (registeredSet.contains(p)) {
                        continue;
                    }
                    if (venue == ExchangeDailyAdapter.Venue.SHFE && ineSet.contains(p)) {
                        continue; // 能源中心品种，留给 INE
                    }
                    if (venue == ExchangeDailyAdapter.Venue.INE && !ineSet.contains(p)) {
                        continue; // INE 只认自己清单里的品种
                    }
                    String existingOwner = owner.get(p);
                    if (existingOwner == null) {
                        // 首次出现 → 认领给当前交易所
                        owner.put(p, venue.name());
                        missing.add(p);
                    }
                    // 已有归属（别所已认领）→ 不算本所缺失，避免同一品种被多个所重复计入
                }
                allMissing.addAll(missing);
                String note = venue == ExchangeDailyAdapter.Venue.DCE
                    ? "该所官网反爬(412)，数据来自东财全市场兜底，品种清单含其他交易所品种；"
                        + "已按「先到先认领」剔除非本所归属品种，归属仍建议人工复核"
                    : null;
                venues.add(new VenueDiscovery(venue.name(), true, traded, registered, missing, note));
            } catch (RuntimeException ex) {
                // DCE 反爬 412、非交易日无数据等：如实记录原因，不中断其他交易所
                venues.add(new VenueDiscovery(venue.name(), false, List.of(), registered, List.of(),
                    ex.getMessage()));
                log.warn("品种发现失败 venue={} date={} 原因={}", venue, date, ex.getMessage());
            }
        }
        String adapterNote = "中金所 CFFEX 适配器尚未实现（ExchangeDailyAdapter.Venue 无此枚举），"
            + "其股指/国债期货品种暂不纳入本报告；不臆造数据。";
        log.info("品种发现完成 date={} 已登记品种={} 缺失={}", date, registered.size(), allMissing);
        return new DiscoveryReport(date.format(YMD_DASH), venues, new ArrayList<>(allMissing), adapterNote);
    }

    /** 已登记品种 → 交易所（取库内 exchange_code，不对照硬编码表）。 */
    private Map<String, String> registeredProductOwners() {
        Map<String, String> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT instrument_code, exchange_code FROM quantpf_instrument WHERE product_type = 'FUTURE'");
        for (Map<String, Object> row : rows) {
            String code = row.get("instrument_code") == null ? null : row.get("instrument_code").toString();
            String ex = row.get("exchange_code") == null ? null : row.get("exchange_code").toString();
            String product = productOfSeriesCode(code);
            if (product != null && ex != null) {
                out.putIfAbsent(product, ex);
            }
        }
        return out;
    }

    /** 库内已登记的期货品种（由 9999/8888 标的反推，去重排序）。 */
    public List<String> registeredProducts() {
        List<String> codes = jdbc.queryForList(
            "SELECT instrument_code FROM quantpf_instrument WHERE product_type = 'FUTURE'", String.class);
        Set<String> set = new TreeSet<>();
        for (String c : codes) {
            String p = productOfSeriesCode(c);
            if (p != null) {
                set.add(p);
            }
        }
        return new ArrayList<>(set);
    }

    // ------------------------------------------------------------ 登记

    /**
     * 登记指定品种的 9999 主连与 8888 加权标的（幂等）。
     *
     * <p>已存在的 {@code (instrument_code, exchange_code)} 一律跳过，不覆盖既有标的
     * ——既有标的上可能挂着版本链、权限、别名等人工维护信息，自动任务无权改动。</p>
     *
     * @param products 品种代码（大小写不敏感）
     * @param tradeDate 用于确定每个品种属于哪个交易所（用该日行情反查）
     */
    @Transactional(rollbackFor = Exception.class)
    public RegisterResult register(List<String> products, String tradeDate) {
        if (products == null || products.isEmpty()) {
            throw new ServiceException("品种清单为空");
        }
        LocalDate date = resolveDiscoveryDate(parseDate(tradeDate), LocalDate.now(MARKET_ZONE));
        // 用当日行情建立 品种 → 交易所 的事实映射（不查硬编码表）
        Map<String, ExchangeDailyAdapter.Venue> productVenue = new LinkedHashMap<>();
        List<String> fetchFailures = new ArrayList<>();
        Set<String> ineSet = new LinkedHashSet<>();
        for (String p : exchangeProps.getIneProducts()) {
            if (p != null) {
                ineSet.add(p.trim().toUpperCase(Locale.ROOT));
            }
        }
        for (ExchangeDailyAdapter.Venue venue : ExchangeDailyAdapter.Venue.values()) {
            try {
                ExchangeDailyAdapter.FetchOutcome outcome = exchangeAdapter.fetch(venue, date);
                for (String p : extractProducts(outcome.quotes())) {
                    // 与 discover 同一套归属规则：SHFE 不认领 INE 品种，INE 只认自己的
                    if (venue == ExchangeDailyAdapter.Venue.SHFE && ineSet.contains(p)) {
                        continue;
                    }
                    if (venue == ExchangeDailyAdapter.Venue.INE && !ineSet.contains(p)) {
                        continue;
                    }
                    productVenue.putIfAbsent(p, venue);
                }
            } catch (RuntimeException ex) {
                fetchFailures.add(venue.name() + ":" + ex.getMessage());
            }
        }
        List<String> requested = new ArrayList<>();
        List<String> details = new ArrayList<>();
        int inserted = 0;
        int skipped = 0;
        for (String raw : products) {
            String product = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
            if (product.isEmpty()) {
                continue;
            }
            requested.add(product);
            ExchangeDailyAdapter.Venue venue = productVenue.get(product);
            if (venue == null) {
                details.add(product + "：在 " + date.format(YMD_DASH)
                    + " 的各交易所行情中未找到该品种，无法确定交易所，跳过（"
                    + String.join("；", fetchFailures) + "）");
                continue;
            }
            for (String suffix : List.of(SUFFIX_MAIN, SUFFIX_WEIGHTED)) {
                String code = product + suffix;
                String kind = SUFFIX_MAIN.equals(suffix) ? "主连" : "加权";
                Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM quantpf_instrument WHERE instrument_code = ? AND exchange_code = ?",
                    Integer.class, code, venue.name());
                if (exists != null && exists > 0) {
                    skipped++;
                    details.add(code + "：已存在，跳过");
                    continue;
                }
                jdbc.update(
                    "INSERT INTO quantpf_instrument (id, pk_id, instrument_code, product_type, market_code, "
                        + "asset_class, exchange_code, instrument_name, currency, lot_size, status, "
                        + "created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))",
                    snowflake.nextId(), snowflake.nextId(), code, "FUTURE", MARKET_CODE, ASSET_CLASS,
                    venue.name(), product + kind, CURRENCY, 1, STATUS_ACTIVE);
                inserted++;
                details.add(code + "：新增（" + venue.name() + "，" + product + kind + "）");
            }
        }
        // 让新登记的品种立即可被加权合成识别（品种→交易所映射）
        for (String p : requested) {
            exchangeProps.getProductExchange().putIfAbsent(p, productVenue.containsKey(p)
                ? productVenue.get(p).name() : null);
        }
        log.info("品种登记完成 请求={} 新增={} 跳过={} 失败交易所={}", requested, inserted, skipped, fetchFailures);
        return new RegisterResult(requested, inserted, skipped, details);
    }

    private static LocalDate parseDate(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String s = v.trim();
        try {
            if (s.length() == 8 && s.chars().allMatch(Character::isDigit)) {
                return LocalDate.parse(s, YMD);
            }
            return LocalDate.parse(s, YMD_DASH);
        } catch (RuntimeException ex) {
            throw new ServiceException("日期格式非法（yyyyMMdd 或 yyyy-MM-dd）：" + v);
        }
    }
}
