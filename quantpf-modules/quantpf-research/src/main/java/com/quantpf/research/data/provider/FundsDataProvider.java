package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** funds.data 空实现（DATA-01 落地）。 */
@Component
public class FundsDataProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "funds.data";
    }

    @Override
    public String datasetRef() {
        return "D20";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady("采集器未上线：funds.data");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("funds.data", "采集器未上线：funds.data");
    }
}