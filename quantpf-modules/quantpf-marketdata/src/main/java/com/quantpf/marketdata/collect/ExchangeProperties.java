package com.quantpf.marketdata.collect;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 交易所官网日行情配置（加权线合成的数据底座）。
 *
 * <p>背景（用户 2026-12-13 授权）：加权线（8888）在技术上可由「全部成分合约按持仓量加权」
 * 合成。经实测，各平台均不提供可直接下载的加权序列，但**交易所官网提供全合约日行情**：</p>
 * <ul>
 *   <li>上期所：{@code /data/tradedata/future/dailydata/kxYYYYMMDD.dat} → JSON</li>
 *   <li>郑商所：{@code /cn/DFSStaticFiles/Future/YYYY/YYYYMMDD/FutureDataDaily.txt} → 定宽文本</li>
 *   <li>大商所：需会话/反爬，当前 412，暂不启用</li>
 *   <li>能源中心(INE)：沿用上期所站点结构</li>
 * </ul>
 *
 * <p>授权条件（用户原话）：<b>「如果计算结果能和那些平台一致，我允许你计算」</b>。
 * 因此本配置配套 {@code WeightedVerifier} 做交叉校验：用东财 datacenter 的独立数据
 * 复算同一日加权价并与库内值比对；校验不通过的品种不得标记为可信。</p>
 */
@Component
@ConfigurationProperties(prefix = "quantpf.marketdata.exchange")
public class ExchangeProperties {

    /** 是否启用交易所官网数据源。 */
    private boolean enabled = true;

    /** 上期所/能源中心日行情模板（{date} 替换为 yyyyMMdd）。 */
    private String shfeDailyUrl =
        "https://www.shfe.com.cn/data/tradedata/future/dailydata/kx{date}.dat";

    /** 郑商所日行情模板（{yyyy}/{date}）。
     *
     * <p>必须用 <b>https</b>：实测 http 会 301 重定向（Java HttpClient 默认不跟随），
     * 导致批量重算整体失败。2026-12-13 实测 https 200、34KB。</p>
     */
    private String czceDailyUrl =
        "https://www.czce.com.cn/cn/DFSStaticFiles/Future/{yyyy}/{date}/FutureDataDaily.txt";

    /** 东财 datacenter 期货全合约报表（大商所反爬时的兜底数据源）。 */
    private String eastmoneyFutuReportUrl =
        "https://datacenter-web.eastmoney.com/api/data/v1/get?reportName=RPT_FUTU_INDEX"
            + "&columns=ALL&pageSize=500&pageNumber={page}&sortColumns=SECUCODE&sortTypes=1"
            + "&filter=(TRADE_DATE%3D%27{date}%27)";

    /** 两次请求最小间隔（毫秒）。 */
    private long minIntervalMs = 1200L;

    /** 连接超时（毫秒）。 */
    private int connectTimeoutMs = 10_000;

    /** 读取超时（毫秒）。 */
    private int readTimeoutMs = 25_000;

    /** 单次响应最大字符数。 */
    private int maxRawChars = 5_000_000;

    /** 允许的域名后缀白名单。 */
    private List<String> allowedHostSuffixes = new ArrayList<>(
        List.of("shfe.com.cn", "czce.com.cn", "dce.com.cn", "ine.cn", "eastmoney.com"));

    /** 品种 → 交易所 映射（加权合成时按品种归组）。 */
    private Map<String, String> productExchange = new LinkedHashMap<>();

    /**
     * 上期能源（INE）品种清单——**用于区分 SHFE 与 INE 的品种归属**。
     *
     * <p>为什么需要它：实测上期所日行情 JSON（{@code kx{date}.dat}）的 22 个字段里
     * <b>没有 EXCHANGEID</b>，而该文件同时包含能源中心的合约，导致无法从数据内部
     * 判断「bc/ec/lu/nr/sc 属于 INE 还是 SHFE」。既然数据给不出答案，就用配置声明——
     * 这属于**可维护的配置**而非散落在业务代码里的硬编码，来源为能源中心官网品种列表。</p>
     *
     * <p>使用时：SHFE 认领时跳过本清单内的品种（留给 INE），INE 只认领本清单内的品种。</p>
     */
    private List<String> ineProducts = new ArrayList<>(
        List.of("SC", "LU", "NR", "BC", "EC"));

    /** 最近请求时间（限速用）。 */
    private transient long lastRequestAt = 0L;

    public ExchangeProperties() {
        // 与 quantpf_instrument 中已登记的 8 个品种对齐
        productExchange.put("RB", "SHFE");
        productExchange.put("AU", "SHFE");
        productExchange.put("SC", "INE");
        productExchange.put("FG", "CZCE");
        productExchange.put("SA", "CZCE");
        productExchange.put("UR", "CZCE");
        productExchange.put("MA", "CZCE");
        productExchange.put("M", "DCE");
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getShfeDailyUrl() {
        return shfeDailyUrl;
    }

    public void setShfeDailyUrl(String shfeDailyUrl) {
        this.shfeDailyUrl = shfeDailyUrl;
    }

    public String getCzceDailyUrl() {
        return czceDailyUrl;
    }

    public void setCzceDailyUrl(String czceDailyUrl) {
        this.czceDailyUrl = czceDailyUrl;
    }

    public String getEastmoneyFutuReportUrl() {
        return eastmoneyFutuReportUrl;
    }

    public void setEastmoneyFutuReportUrl(String eastmoneyFutuReportUrl) {
        this.eastmoneyFutuReportUrl = eastmoneyFutuReportUrl;
    }

    public long getMinIntervalMs() {
        return minIntervalMs;
    }

    public void setMinIntervalMs(long minIntervalMs) {
        this.minIntervalMs = minIntervalMs;
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public int getReadTimeoutMs() {
        return readTimeoutMs;
    }

    public void setReadTimeoutMs(int readTimeoutMs) {
        this.readTimeoutMs = readTimeoutMs;
    }

    public int getMaxRawChars() {
        return maxRawChars;
    }

    public void setMaxRawChars(int maxRawChars) {
        this.maxRawChars = maxRawChars;
    }

    public List<String> getAllowedHostSuffixes() {
        return allowedHostSuffixes;
    }

    public void setAllowedHostSuffixes(List<String> allowedHostSuffixes) {
        this.allowedHostSuffixes = allowedHostSuffixes == null
            ? new ArrayList<>() : allowedHostSuffixes;
    }

    public Map<String, String> getProductExchange() {
        return productExchange;
    }

    public void setProductExchange(Map<String, String> productExchange) {
        this.productExchange = productExchange == null ? new LinkedHashMap<>() : productExchange;
    }

    public List<String> getIneProducts() {
        return ineProducts;
    }

    public void setIneProducts(List<String> ineProducts) {
        this.ineProducts = ineProducts == null ? new ArrayList<>() : ineProducts;
    }

    public long getLastRequestAt() {
        return lastRequestAt;
    }

    public void setLastRequestAt(long lastRequestAt) {
        this.lastRequestAt = lastRequestAt;
    }
}
