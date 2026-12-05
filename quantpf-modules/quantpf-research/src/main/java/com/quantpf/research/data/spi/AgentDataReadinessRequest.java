package com.quantpf.research.data.spi;

import java.util.List;

/** D0 请求 DTO（POST /readiness）。 */
public record AgentDataReadinessRequest(String market, String asOf, String analysisDate,
                                        List<String> datasets) {
}