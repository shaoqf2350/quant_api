package com.quantpf.research.data.spi;

/** D1 精确 DTO。 */
public record AgentMarketBarsRequest(String market, String symbol, String asOf, String analysisDate,
                                     String period, String startDate, String endDate, String adjust) {
}