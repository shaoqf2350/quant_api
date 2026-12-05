package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** news.industry 空实现（DATA-01 落地）。 */
@Component
public class NewsIndustryProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "news.industry";
    }

    @Override
    public String datasetRef() {
        return "D8";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady("采集器未上线：news.industry");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("news.industry", "采集器未上线：news.industry");
    }
}