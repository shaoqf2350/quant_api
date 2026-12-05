package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** futures.supply-demand 空实现（DATA-01 落地）。 */
@Component
public class FuturesSupplyDemandProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "futures.supply-demand";
    }

    @Override
    public String datasetRef() {
        return "D18";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady("采集器未上线：futures.supply-demand");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("futures.supply-demand", "采集器未上线：futures.supply-demand");
    }
}