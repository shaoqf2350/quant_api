package com.quantpf.research.data.tushare;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/** 采集器配置（默认关闭）。 */
@Component
@ConfigurationProperties(prefix = "quantpf.research.data.collector")
public class CollectorProperties {

    private boolean enabled;
    private int backfillDays = 5;
    private boolean fullBackfill;
    private List<String> instruments = List.of();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getBackfillDays() {
        return backfillDays;
    }

    public void setBackfillDays(int backfillDays) {
        this.backfillDays = backfillDays;
    }

    public boolean isFullBackfill() {
        return fullBackfill;
    }

    public void setFullBackfill(boolean fullBackfill) {
        this.fullBackfill = fullBackfill;
    }

    public List<String> getInstruments() {
        return instruments;
    }

    public void setInstruments(List<String> instruments) {
        this.instruments = instruments == null ? List.of() : instruments;
    }
}