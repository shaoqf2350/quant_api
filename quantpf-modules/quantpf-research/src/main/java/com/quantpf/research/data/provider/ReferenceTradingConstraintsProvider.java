package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** reference.trading-constraints 空实现（DATA-01 落地）。 */
@Component
public class ReferenceTradingConstraintsProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "reference.trading-constraints";
    }

    @Override
    public String datasetRef() {
        return "D25";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady("采集器未上线：reference.trading-constraints");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("reference.trading-constraints", "采集器未上线：reference.trading-constraints");
    }
}