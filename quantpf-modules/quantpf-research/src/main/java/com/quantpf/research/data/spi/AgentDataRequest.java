package com.quantpf.research.data.spi;

/** 数据请求（详设 §5.10.1 最小入参）。 */
public record AgentDataRequest(String dataset, String market, String symbol, String asOf, String analysisDate,
                               String period, String startDate, String endDate, String adjust, String benchmark,
                               ResearchContext researchContext) {

    /** 兼容既有调用方：不带研讨上下文。 */
    public AgentDataRequest(String dataset, String market, String symbol, String asOf, String analysisDate,
                            String period, String startDate, String endDate, String adjust, String benchmark) {
        this(dataset, market, symbol, asOf, analysisDate, period, startDate, endDate, adjust, benchmark, null);
    }

    public AgentDataRequest(String dataset, String market, String symbol, String asOf, String analysisDate) {
        this(dataset, market, symbol, asOf, analysisDate, null, null, null, null, null, null);
    }

    public AgentDataRequest(String dataset, String market, String symbol, String asOf, String analysisDate,
                            String period, String startDate, String endDate, String adjust) {
        this(dataset, market, symbol, asOf, analysisDate, period, startDate, endDate, adjust, null, null);
    }
}
