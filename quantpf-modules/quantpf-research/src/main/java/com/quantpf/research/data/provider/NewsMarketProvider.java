package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/** news.market 空实现（DATA-01 落地）。 */
@Component
public class NewsMarketProvider implements AgentDatasetProvider {

    @Override
    public String datasetName() {
        return "news.market";
    }

    @Override
    public String datasetRef() {
        return "D9";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady("采集器未上线：news.market");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("news.market", "采集器未上线：news.market");
    }
}