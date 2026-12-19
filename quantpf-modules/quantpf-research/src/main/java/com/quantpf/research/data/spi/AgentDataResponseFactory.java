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
        boolean anyReady = false;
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
            if (!"READY".equals(item.status())) {
                allReady = false;
            }
            if (!"READY".equals(item.status()) && !"PARTIAL".equals(item.status())) {
                anyNotReady = true;
                // D0 是 26 项总览：细粒度原因码由各数据集接口的 provider 给出；
                // 总览只保证“未就绪”这一层可结构化，旧 dataset/reason 字段仍保留。
                MissingItem itemMissing = MissingItem.of(item.name(), MissingReasonCode.NOT_READY,
                    item.missingReason() == null || item.missingReason().isBlank()
                        ? "未提供缺失原因" : item.missingReason());
                missing.add(itemMissing.toJson());
            }
            if ("READY".equals(item.status())) {
                anyReady = true;
            }
            if ("PARTIAL".equals(item.status())) {
                anyPartial = true;
            }
        }
        // 四组合口径（§5.10.0.1 ③）：全 READY→READY；有 READY 有非 READY→PARTIAL；
        // 无 READY 但有 PARTIAL→PARTIAL（易错点，不得判 NOT_READY）；全 NOT_READY→NOT_READY。
        String dataStatus = allReady ? "READY" : (anyReady || anyPartial) ? "PARTIAL" : "NOT_READY";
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