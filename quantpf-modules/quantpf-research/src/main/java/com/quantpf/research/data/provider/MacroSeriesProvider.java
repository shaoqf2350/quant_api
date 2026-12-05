package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** macro.series 空实现（DATA-01 落地）。 */
@Component
public class MacroSeriesProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "macro.series";
    }

    @Override
    public String datasetRef() {
        return "D10";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady("采集器未上线：macro.series");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("macro.series", "采集器未上线：macro.series");
    }
}