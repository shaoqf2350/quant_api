package com.quantpf.marketdata.collect;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 腾讯行情源配置（P5 补充：A 股前复权与成交额缺口）。
 *
 * <p>新浪 A 股日线不提供成交额/换手率/复权因子，腾讯 {@code fqkline} 同时提供
 * {@code qfq/hfq/none} 三种口径与成交量，故作为**补充源**接入。
 * 腾讯只作为补充，不替代新浪：同一标的同一日期不得由两源重复写入（见 collection service 的
 * 来源互斥检查）。</p>
 */
@Component
@ConfigurationProperties(prefix = "quantpf.marketdata.tencent")
public class TencentProperties {

    /** 是否启用腾讯补充源。 */
    private boolean enabled = true;

    /** 前复权/后复权日线端点。 */
    private String klineUrl = "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get";

    /** 单次请求最多返回条数（腾讯上限较大，仍显式限制以便分批）。 */
    private int maxBarsPerRequest = 640;

    /** 两次请求最小间隔（毫秒），主动限速避免被封。 */
    private long minIntervalMs = 1500L;

    /** 单次响应最大字符数，防异常大包。 */
    private int maxRawChars = 2_000_000;

    /** 允许的域名后缀白名单（防配置漂移导致 SSRF）。 */
    private List<String> allowedHostSuffixes = new ArrayList<>(List.of("gtimg.cn"));

    /** 连接超时（毫秒）。 */
    private int connectTimeoutMs = 10_000;

    /** 读取超时（毫秒）。 */
    private int readTimeoutMs = 20_000;

    /** 最近一次请求时间戳，用于限速。 */
    private transient long lastRequestAt = 0L;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getKlineUrl() {
        return klineUrl;
    }

    public void setKlineUrl(String klineUrl) {
        this.klineUrl = klineUrl;
    }

    public int getMaxBarsPerRequest() {
        return maxBarsPerRequest;
    }

    public void setMaxBarsPerRequest(int maxBarsPerRequest) {
        this.maxBarsPerRequest = maxBarsPerRequest;
    }

    public long getMinIntervalMs() {
        return minIntervalMs;
    }

    public void setMinIntervalMs(long minIntervalMs) {
        this.minIntervalMs = minIntervalMs;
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

    public long getLastRequestAt() {
        return lastRequestAt;
    }

    public void setLastRequestAt(long lastRequestAt) {
        this.lastRequestAt = lastRequestAt;
    }
}
