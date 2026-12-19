package com.quantpf.research.message.cninfo;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 巨潮单源公告试点配置（设计 §4.1）。默认全部关闭，且不代表已获得任何数据用途许可。
 */
@Component
@ConfigurationProperties(prefix = "quantpf.research.data.cninfo.pilot")
public class CninfoPilotProperties {

    /** 采集总开关；关闭时不发外部请求。 */
    private boolean collectEnabled = false;
    /** 站内展示开关；关闭时来源消息不进入普通阅读。 */
    private boolean displayEnabled = false;
    /** 研究外发开关；关闭时 D6–D9 不返回来源消息。 */
    private boolean researchEgressEnabled = false;
    /** 试点标的：市场代码，如 SSE:600519、SZSE:000002。 */
    private List<String> instruments = new ArrayList<>();
    /** 首次回看天数（含当天）。 */
    private int lookbackDays = 14;
    /** 常态补扫天数。 */
    private int windowDays = 2;
    private int pageSize = 30;
    private int maxPages = 10;
    private long minIntervalMillis = 1000L;
    private int connectTimeoutSeconds = 5;
    private int requestTimeoutSeconds = 12;
    /** 映射缓存有效期（小时）。 */
    private int mappingCacheHours = 24;

    public boolean isCollectEnabled() {
        return collectEnabled;
    }

    public void setCollectEnabled(boolean collectEnabled) {
        this.collectEnabled = collectEnabled;
    }

    public boolean isDisplayEnabled() {
        return displayEnabled;
    }

    public void setDisplayEnabled(boolean displayEnabled) {
        this.displayEnabled = displayEnabled;
    }

    public boolean isResearchEgressEnabled() {
        return researchEgressEnabled;
    }

    public void setResearchEgressEnabled(boolean researchEgressEnabled) {
        this.researchEgressEnabled = researchEgressEnabled;
    }

    public List<String> getInstruments() {
        return instruments;
    }

    public void setInstruments(List<String> instruments) {
        this.instruments = instruments == null ? new ArrayList<>() : instruments;
    }

    public int getLookbackDays() {
        return Math.max(1, lookbackDays);
    }

    public void setLookbackDays(int lookbackDays) {
        this.lookbackDays = lookbackDays;
    }

    public int getWindowDays() {
        return Math.max(1, windowDays);
    }

    public void setWindowDays(int windowDays) {
        this.windowDays = windowDays;
    }

    public int getPageSize() {
        return Math.min(50, Math.max(1, pageSize));
    }

    public void setPageSize(int pageSize) {
        this.pageSize = pageSize;
    }

    public int getMaxPages() {
        return Math.max(1, maxPages);
    }

    public void setMaxPages(int maxPages) {
        this.maxPages = maxPages;
    }

    public long getMinIntervalMillis() {
        return Math.max(0L, minIntervalMillis);
    }

    public void setMinIntervalMillis(long minIntervalMillis) {
        this.minIntervalMillis = minIntervalMillis;
    }

    public int getConnectTimeoutSeconds() {
        return Math.max(1, connectTimeoutSeconds);
    }

    public void setConnectTimeoutSeconds(int connectTimeoutSeconds) {
        this.connectTimeoutSeconds = connectTimeoutSeconds;
    }

    public int getRequestTimeoutSeconds() {
        return Math.max(1, requestTimeoutSeconds);
    }

    public void setRequestTimeoutSeconds(int requestTimeoutSeconds) {
        this.requestTimeoutSeconds = requestTimeoutSeconds;
    }

    public int getMappingCacheHours() {
        return Math.max(1, mappingCacheHours);
    }

    public void setMappingCacheHours(int mappingCacheHours) {
        this.mappingCacheHours = mappingCacheHours;
    }
}
