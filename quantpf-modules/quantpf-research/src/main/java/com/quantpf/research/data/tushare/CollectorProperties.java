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

    /** 指数标的（DATA-05 第一批）：走 index_daily，只落 asset_class='INDEX' 的标的。 */
    private List<String> indexInstruments = List.of();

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
        this.instruments = clean(instruments);
    }

    public List<String> getIndexInstruments() {
        return indexInstruments;
    }

    public void setIndexInstruments(List<String> indexInstruments) {
        this.indexInstruments = clean(indexInstruments);
    }

    /** 空串/空白项不得成为“标的”：默认 `${...:}` 绑定出空集合时也要保持“不采”。 */
    private static List<String> clean(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream().filter(v -> v != null && !v.isBlank()).map(String::trim).toList();
    }
}