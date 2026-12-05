package com.quantpf.research.data.spi;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** D0 响应外壳工厂（逐字 §5.10.1）。 */
@Service
public class AgentDataResponseFactory {

    public Map<String, Object> readiness(String asOf, String analysisDate, String membership,
                                         List<DatasetReadinessService.Item> items, Instant fetchedAt) {
        List<Map<String, Object>> datasets = new ArrayList<>();
        List<Map<String, Object>> missing = new ArrayList<>();
        boolean allReady = true;
        boolean anyPartial = false;
        boolean anyNotReady = false;
        for (DatasetReadinessService.Item item : items) {
            Map<String, Object> coverage = new LinkedHashMap<>();
            coverage.put("from", item.coverageFrom() == null ? null : item.coverageFrom().toString());
            coverage.put("to", item.coverageTo() == null ? null : item.coverageTo().toString());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", item.name());
            row.put("status", item.status());
            row.put("coverage", coverage);
            row.put("count", item.count() == null ? 0L : item.count());
            row.put("missingReason", item.missingReason());
            datasets.add(row);
            if (!"READY".equals(item.status()) && !"PARTIAL".equals(item.status())) {
                allReady = false;
                anyNotReady = true;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("dataset", item.name());
                m.put("reason", item.missingReason());
                missing.add(m);
            }
            if ("PARTIAL".equals(item.status())) {
                anyPartial = true;
            }
        }
        String dataStatus = anyNotReady ? "NOT_READY" : anyPartial ? "PARTIAL" : "READY";
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("ready", allReady && !anyNotReady);
        data.put("datasets", datasets);

        Map<String, Object> source = new LinkedHashMap<>();
        source.put("provider", "tushare");
        source.put("interface", "readiness");
        source.put("membership", membership);
        source.put("fetchedAt", fetchedAt.toString());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("schemaVersion", "qpf.agent.data.v1");
        body.put("ok", true);
        body.put("dataStatus", dataStatus);
        body.put("asOf", asOf);
        body.put("analysisDate", analysisDate);
        body.put("marketTimezone", "Asia/Shanghai");
        body.put("source", source);
        body.put("data", data);
        body.put("missing", missing);
        body.put("warnings", List.of());
        return body;
    }
}