package com.quantpf.marketdata.collect;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 新浪财经行情采集配置（《过渡期免费数据源接入方案_详细设计》§3.3）。
 *
 * <p>2026-12-12 本机实测：东财 push2his 子域被网络层阻断（TCP 443 可连但 TLS 被主动关闭），
 * 新浪期货日线与 A 股日线均可用，故新浪作为可立即联调的主链路；东财 Adapter 保留，
 * 网络恢复后即可启用（两者共用同一套采集服务与落库口径）。</p>
 */
@Component
@ConfigurationProperties(prefix = "quantpf.marketdata.sina")
public class SinaProperties {

    /** 是否允许调用（false 时采集服务直接拒绝）。 */
    private boolean enabled = true;

    /** 期货日线 JSONP 接口。 */
    private String futuresDailyUrl = "https://stock2.finance.sina.com.cn/futures/api/jsonp.php/var%20_x=/InnerFuturesNewService.getDailyKLine";

    /** A 股日线接口。 */
    private String stockDailyUrl = "https://money.finance.sina.com.cn/quotes_service/api/json_v2.php/CN_MarketData.getKLineData";

    /** 两次请求最小间隔（毫秒）。 */
    private long minIntervalMs = 1500;

    private long connectTimeoutSeconds = 10;

    private long readTimeoutSeconds = 30;

    /** 单次响应原始内容最大字符数（期货全量日线约 0.5MB，留余量）。 */
    private int maxRawChars = 2_000_000;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getFuturesDailyUrl() {
        return futuresDailyUrl;
    }

    public void setFuturesDailyUrl(String futuresDailyUrl) {
        this.futuresDailyUrl = futuresDailyUrl;
    }

    public String getStockDailyUrl() {
        return stockDailyUrl;
    }

    public void setStockDailyUrl(String stockDailyUrl) {
        this.stockDailyUrl = stockDailyUrl;
    }

    public long getMinIntervalMs() {
        return minIntervalMs;
    }

    public void setMinIntervalMs(long minIntervalMs) {
        this.minIntervalMs = minIntervalMs;
    }

    public long getConnectTimeoutSeconds() {
        return connectTimeoutSeconds;
    }

    public void setConnectTimeoutSeconds(long connectTimeoutSeconds) {
        this.connectTimeoutSeconds = connectTimeoutSeconds;
    }

    public long getReadTimeoutSeconds() {
        return readTimeoutSeconds;
    }

    public void setReadTimeoutSeconds(long readTimeoutSeconds) {
        this.readTimeoutSeconds = readTimeoutSeconds;
    }

    public int getMaxRawChars() {
        return maxRawChars;
    }

    public void setMaxRawChars(int maxRawChars) {
        this.maxRawChars = maxRawChars;
    }
}
