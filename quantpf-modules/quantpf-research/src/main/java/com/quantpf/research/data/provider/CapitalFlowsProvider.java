package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** capital.flows 空实现（DATA-01 落地）。 */
@Component
public class CapitalFlowsProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "capital.flows";
    }

    @Override
    public String datasetRef() {
        return "D17";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady("采集器未上线：capital.flows");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("capital.flows", "采集器未上线：capital.flows");
    }
}