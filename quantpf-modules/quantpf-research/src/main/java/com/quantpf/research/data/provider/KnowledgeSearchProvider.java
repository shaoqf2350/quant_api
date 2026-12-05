package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** knowledge.search 空实现（DATA-01 落地）。 */
@Component
public class KnowledgeSearchProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "knowledge.search";
    }

    @Override
    public String datasetRef() {
        return "D21";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady(DatasetNotReadyShape.reasonFor(datasetName()));
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        return DatasetNotReadyShape.notReady(datasetName());
    }
}