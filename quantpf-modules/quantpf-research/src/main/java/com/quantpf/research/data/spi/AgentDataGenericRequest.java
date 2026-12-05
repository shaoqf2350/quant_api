package com.quantpf.research.data.spi;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 24 个接口的本轮通用 DTO（class 而非 record：需要 @JsonAnySetter 承接未知字段）。
 */
public class AgentDataGenericRequest {

    private String market;
    private String symbol;
    private String asOf;
    private String analysisDate;
    private final Map<String, Object> extras = new LinkedHashMap<>();

    public String market() {
        return market;
    }

    public void setMarket(String market) {
        this.market = market;
    }

    public String symbol() {
        return symbol;
    }

    public void setSymbol(String symbol) {
        this.symbol = symbol;
    }

    public String asOf() {
        return asOf;
    }

    public void setAsOf(String asOf) {
        this.asOf = asOf;
    }

    public String analysisDate() {
        return analysisDate;
    }

    public void setAnalysisDate(String analysisDate) {
        this.analysisDate = analysisDate;
    }

    public Map<String, Object> extras() {
        return extras;
    }

    @com.fasterxml.jackson.annotation.JsonAnySetter
    public void any(String key, Object value) {
        extras.put(key, value);
    }
}