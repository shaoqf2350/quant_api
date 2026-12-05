package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** fundamentals.profile 空实现（DATA-01 落地）。 */
@Component
public class FundamentalsProfileProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "fundamentals.profile";
    }

    @Override
    public String datasetRef() {
        return "D12";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady("采集器未上线：fundamentals.profile");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("fundamentals.profile", "采集器未上线：fundamentals.profile");
    }
}