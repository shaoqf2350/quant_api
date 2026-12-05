package com.quantpf.research.data.spi;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** AGENT-DATA 统一外壳（§5.10.1）：readiness 之外的 25 个接口共用。 */
public class AgentDataEnvelope {

    private AgentDataEnvelope() {
    }

    /**
     * 组装数据接口响应。
     *
     * @param dataset    数据集
     * @param slice      切片（可为 Nothing 视图）
     * @param asOf       请求 asOf
     * @param analysisDate 市场本地日
     * @param membership 数据源授权状态
     * @return 响应体
     */
    public static Map<String, Object> of(String dataset, ProviderSlice slice, String asOf, String analysisDate,
                                         String membership) {
        List<Map<String, Object>> missing = new ArrayList<>();
        for (MissingItem item : slice.missing() == null ? List.<MissingItem>of() : slice.missing()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("dataset", item.dataset());
            row.put("reason", item.reason());
            missing.add(row);
        }
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("provider", "tushare");
        source.put("interface", dataset);
        source.put("membership", membership);
        source.put("fetchedAt", Instant.now().toString());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("schemaVersion", "qpf.agent.data.v1");
        body.put("ok", true);
        body.put("dataStatus", slice.dataStatus());
        body.put("asOf", asOf);
        body.put("analysisDate", analysisDate);
        body.put("marketTimezone", "Asia/Shanghai");
        body.put("source", source);
        body.put("data", slice.data());
        body.put("missing", missing);
        body.put("warnings", slice.warnings() == null ? List.of() : slice.warnings());
        return body;
    }
}