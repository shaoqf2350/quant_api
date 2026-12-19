package com.quantpf.marketdata.collect;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 东方财富行情采集配置（《过渡期免费数据源接入方案_详细设计》§3.3/§11.1）。
 * <p>来源默认低频起步（1.5s 间隔）；未取得平台明确许可前不提高频率。</p>
 */
@Component
@ConfigurationProperties(prefix = "quantpf.marketdata.eastmoney")
public class EastmoneyProperties {

    /** 是否允许采集调用（false 时 Service 直接拒绝，不发网络请求）。 */
    private boolean enabled = true;

    /** K 线接口地址（host 必须为 *.eastmoney.com，代码内做 allowlist 校验）。 */
    private String klineUrl = "https://push2his.eastmoney.com/api/qt/stock/kline/get";

    /** 两次请求最小间隔（毫秒），过渡期保守默认 1500。 */
    private long minIntervalMs = 1500;

    /** 连接超时（秒）。 */
    private long connectTimeoutSeconds = 10;

    /** 读取超时（秒）。 */
    private long readTimeoutSeconds = 30;

    /** 单次响应原始内容最大字符数，超出提示缩小日期窗口。 */
    private int maxRawChars = 400_000;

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
