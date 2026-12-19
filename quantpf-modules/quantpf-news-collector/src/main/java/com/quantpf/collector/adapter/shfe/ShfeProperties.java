package com.quantpf.collector.adapter.shfe;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 上期所日行情 adapter 配置。
 *
 * <p>官方未声明明确限速；默认取保守值：120 秒/次、30 次/小时、100 次/日。
 * 仅影响该 adapter，不影响巨潮主线或任务 5 开关。</p>
 */
@Component
@ConfigurationProperties(prefix = "quantpf.collector.shfe")
public class ShfeProperties {

    /** 正式 adapter 默认关闭，避免误采集；由源记录 enabled + 引擎开关共同决定。 */
    private boolean enabled = false;

    /** 日行情模板；{date} 替换为 yyyyMMdd。 */
    private String dailyUrlTemplate =
        "https://www.shfe.com.cn/data/tradedata/future/dailydata/kx{date}.dat";

    /** 同一 adapter 两次请求的最小间隔。 */
    private long minIntervalMillis = 120_000L;
    private int maxPerHour = 30;
    private int maxPerDay = 100;

    private int connectTimeoutSeconds = 15;
    private String userAgent = "QuantPF-collector/1.0";
    private String referer = "https://www.shfe.com.cn/";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getDailyUrlTemplate() {
        return dailyUrlTemplate;
    }

    public void setDailyUrlTemplate(String dailyUrlTemplate) {
        if (dailyUrlTemplate == null || dailyUrlTemplate.isBlank()) {
            throw new IllegalArgumentException("dailyUrlTemplate 不得为空");
        }
        this.dailyUrlTemplate = dailyUrlTemplate;
    }

    public long getMinIntervalMillis() {
        return minIntervalMillis;
    }

    public void setMinIntervalMillis(long minIntervalMillis) {
        this.minIntervalMillis = Math.max(1_000L, minIntervalMillis);
    }

    public int getMaxPerHour() {
        return maxPerHour;
    }

    public void setMaxPerHour(int maxPerHour) {
        this.maxPerHour = Math.max(1, maxPerHour);
    }

    public int getMaxPerDay() {
        return maxPerDay;
    }

    public void setMaxPerDay(int maxPerDay) {
        this.maxPerDay = Math.max(1, maxPerDay);
    }

    public int getConnectTimeoutSeconds() {
        return connectTimeoutSeconds;
    }

    public void setConnectTimeoutSeconds(int connectTimeoutSeconds) {
        this.connectTimeoutSeconds = Math.max(1, connectTimeoutSeconds);
    }

    public String getUserAgent() {
        return userAgent;
    }

    public void setUserAgent(String userAgent) {
        this.userAgent = userAgent;
    }

    public String getReferer() {
        return referer;
    }

    public void setReferer(String referer) {
        this.referer = referer;
    }
}
