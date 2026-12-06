package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * D0 自条目（R24 修正）：视图本身是"聚合就绪视图"，不依赖采集器在线，
 * 因此 probe 固定 READY、count = 覆盖的数据项数（25 个 D1–D25）。
 *
 * <p>load 仍然抛 NOT_READY：D0 的数据由 readiness 接口整体返回，
 * 不存在"单个 readiness 数据集切片"这回事，避免 TA 误以为可以按 dataset 取。</p>
 */
@Component
public class ReadinessProvider implements AgentDatasetProvider {

    /** D0 覆盖的数据项数：D1–D25 共 25 条（不含 readiness 自身）。 */
    public static final long COVERED_DATASETS = 25L;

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
        return ReadinessProbe.ready(null, null, COVERED_DATASETS, null);
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        throw new DatasetNotReadyException("readiness", "采集器未上线：readiness");
    }
}