package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** fundamentals.earnings-calendar 空实现（DATA-01 落地）。 */
@Component
public class FundamentalsEarningsCalendarProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "fundamentals.earnings-calendar";
    }

    @Override
    public String datasetRef() {
        return "D14";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady("采集器未上线：fundamentals.earnings-calendar");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("fundamentals.earnings-calendar", "采集器未上线：fundamentals.earnings-calendar");
    }
}