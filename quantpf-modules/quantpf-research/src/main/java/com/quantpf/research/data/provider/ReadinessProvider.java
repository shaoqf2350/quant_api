package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** readiness 空实现（DATA-01 落地）。 */
@Component
public class ReadinessProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "readiness";
    }

    @Override
    public String datasetRef() {
        return "D0";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady("采集器未上线：readiness");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("readiness", "采集器未上线：readiness");
    }
}