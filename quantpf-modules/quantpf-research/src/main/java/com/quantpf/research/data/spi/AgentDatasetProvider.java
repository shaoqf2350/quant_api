package com.quantpf.research.data.spi;

import java.util.Set;

/** 数据集提供方 SPI（详设 §8.1.1）。 */
public interface AgentDatasetProvider {
    String datasetName();
    String datasetRef();
    Set<String> supportedMarkets();
    ReadinessProbe probe(ProbeContext context);
    ProviderSlice load(AgentDataRequest request);

    /** 是否为注册表补的占位实现（未实现 ⇒ 派发/直调 503）。 */
    default boolean placeholder() {
        return false;
    }
}