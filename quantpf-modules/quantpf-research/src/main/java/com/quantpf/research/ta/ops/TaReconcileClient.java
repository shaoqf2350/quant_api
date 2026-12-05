package com.quantpf.research.ta.ops;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * TA-3 对账客户端（详设 §5.5）。只读远端。
 */
@Service
public class TaReconcileClient {

    private static final Logger LOG = LoggerFactory.getLogger(TaReconcileClient.class);

    private final TaOpsProperties properties;
    private final TaHttpClient http;
    private final JsonMapper json = JsonMapper.builder().build();

    public TaReconcileClient(TaOpsProperties properties, TaHttpClient http) {
        this.properties = properties;
        this.http = http;
    }

    /**
     * 对账查询。
     *
     * @param command 入参
     * @return 出参
     */
    public TaReconcileResponse reconcile(TaReconcileCommand command) {
        if (!properties.usable()) {
            throw TaOpsException.unavailable("TA 出站未配置");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dateFrom", command.dateFrom());
        body.put("dateTo", command.dateTo());
        body.put("PCodes", command.pCodes());
        body.put("cursor", command.cursor());
        body.put("limit", command.limit());
        byte[] bytes;
        try {
            bytes = json.writeValueAsBytes(body);
        } catch (RuntimeException ex) {
            throw TaOpsException.invalidParam();
        }
        long start = System.nanoTime();
        try {
            JsonNode root = http.post("/api/dify/tasks/reconcile", bytes, UUID.randomUUID().toString(),
                java.time.Duration.ofSeconds(60));
            TaReconcileResponse response = TaReconcileResponse.parse(root);
            LOG.info("TA-3 响应：tasks={}，total={}，durationMs={}", response.tasks().size(), response.total(),
                (System.nanoTime() - start) / 1_000_000);
            return response;
        } catch (TaOpsException ex) {
            LOG.warn("TA-3 失败：code={}，durationMs={}", ex.code(), (System.nanoTime() - start) / 1_000_000);
            throw ex;
        }
    }
}