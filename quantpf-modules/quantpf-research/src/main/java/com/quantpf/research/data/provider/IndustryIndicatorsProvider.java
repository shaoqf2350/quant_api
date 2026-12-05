package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** industry.indicators 空实现（DATA-01 落地）。 */
@Component
public class IndustryIndicatorsProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "industry.indicators";
    }

    @Override
    public String datasetRef() {
        return "D23";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady("采集器未上线：industry.indicators");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("industry.indicators", "采集器未上线：industry.indicators");
    }
}