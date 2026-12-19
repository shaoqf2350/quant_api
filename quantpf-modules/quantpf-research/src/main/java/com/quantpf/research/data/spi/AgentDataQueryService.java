package com.quantpf.research.data.spi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据接口统一门禁（详设 §5.10.1 第 9 行）：占位 → 503；未就绪 → 200 NOT_READY；就绪 → 按 slice 组装。
 */
@Service
public class AgentDataQueryService {

    private static final Logger LOG = LoggerFactory.getLogger(AgentDataQueryService.class);

    private final DatasetProviderRegistry registry;

    public AgentDataQueryService(DatasetProviderRegistry registry) {
        this.registry = registry;
    }

    /**
     * 读取数据集。
     *
     * @param dataset 数据集名
     * @param raw     原始入参
     * @return 切片
     */
    public ProviderSlice read(String dataset, Map<String, Object> raw) {
        AgentDatasetProvider provider = registry.get(dataset);
        if (provider == null || provider.placeholder()) {
            throw new DatasetUnavailableException(dataset);
        }
        AgentDataRequest request = new AgentDataRequest(dataset, str(raw, "market"), str(raw, "symbol"),
            str(raw, "asOf"), str(raw, "analysisDate"), str(raw, "period"), str(raw, "startDate"),
            str(raw, "endDate"), str(raw, "adjust"), str(raw, "benchmark"), context(raw));
        try {
            ProviderSlice slice = provider.load(request);
            if (slice == null) {
                return new ProviderSlice("NOT_READY", null, new SourceInfo(null, "tushare"),
                    List.of(MissingItem.of(dataset, MissingReasonCode.UPSTREAM_ERROR, "源头无数据")),
                    List.of(), Instant.now());
            }
            return slice;
        } catch (DatasetNotReadyException ex) {
            LOG.info("数据接口未就绪：{}，reason={}", dataset, ex.getMessage());
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("dataset", dataset);
            return new ProviderSlice("NOT_READY", null, new SourceInfo(null, "tushare"),
                List.of(MissingItem.of(dataset, ex.reasonCode(), ex.getMessage())),
                List.of(), Instant.now());
        }
    }

    static String str(Map<String, Object> raw, String key) {
        Object value = raw == null ? null : raw.get(key);
        return value == null ? null : String.valueOf(value);
    }

    /** 只接受 Controller 验签后放入的上下文；缺失即视为旧调用方。 */
    static ResearchContext context(Map<String, Object> raw) {
        Object value = raw == null ? null : raw.get(ResearchContext.RAW_KEY);
        return value instanceof ResearchContext ctx ? ctx : null;
    }
}