package com.quantpf.research.ta.ops;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * TA-4 修复客户端（详设 §5.6）：POST {@code /api/dify/tasks/repair}，30 秒超时，不重试。
 */
@Service
public class TaRepairClient {

    private static final Logger LOG = LoggerFactory.getLogger(TaRepairClient.class);
    public static final String PATH_REPAIR = "/api/dify/tasks/repair";

    private final TaHttpClient http;
    private final JsonMapper json = JsonMapper.builder().build();

    public TaRepairClient(TaHttpClient http) {
        this.http = http;
    }

    /**
     * 发起修复。
     *
     * @param command 入参
     * @return 出参
     */
    public TaRepairResponse repair(TaRepairCommand command) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("PCode", command.pcode());
        body.put("TASCode", command.tasCode());
        body.put("symbol", command.symbol());
        body.put("action", command.action());
        byte[] bytes = json.writeValueAsBytes(body);
        String requestId = UUID.randomUUID().toString();
        long start = System.nanoTime();
        JsonNode root = http.post(PATH_REPAIR, bytes, requestId, Duration.ofSeconds(30));
        TaRepairResponse response = TaRepairResponse.parse(root);
        LOG.info("TA-4 响应：requestId={}，PCode={}，TASCode={}，action={}，status={}，durationMs={}", requestId,
            command.pcode(), command.tasCode(), command.action(), response.status(),
            (System.nanoTime() - start) / 1_000_000);
        return response;
    }
}