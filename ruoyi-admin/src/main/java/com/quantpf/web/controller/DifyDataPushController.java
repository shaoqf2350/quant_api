package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.common.dify.DifyAppClient;
import com.quantpf.common.dify.DifyAppType;
import com.quantpf.common.dify.DifyRequest;
import com.quantpf.common.dify.DifyResult;
import com.quantpf.research.data.spi.AgentDataAuditService;
import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.AgentDataResponseFactory;
import com.quantpf.research.data.spi.DatasetProviderRegistry;
import com.quantpf.research.data.spi.DatasetReadinessService;
import com.quantpf.research.data.spi.ProviderSlice;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.R;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dify 路线 A（PUSH）：把我方 readiness + market.bars 切片推给 Dify 工作流 {@code /v1/workflows/run}。
 *
 * <p>与 {@link DifyAppController} 的分工：那边是会话式对话（chat/agent-chat），这里是数据推送（workflow）。
 * 只做单向 push，不提供任何 Dify → 我方的回调入口（路线 B 作用域缺口未裁定，禁止在本轮出现）。</p>
 *
 * <p>密钥纪律：api-key 只从 env 注入（{@code quantpf.dify.apps.workflow.api-key}），不回显、不落日志；
 * 日志只记录 runId 与 payload 长度。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Tag(name = "Dify 数据推送", description = "路线 A：readiness + market.bars 切片推送至 Dify 工作流")
@RestController
@RequestMapping("/api/quant/dify")
public class DifyDataPushController {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final DatasetReadinessService service;
    private final AgentDataResponseFactory factory;
    private final AgentDataAuditService audit;
    private final DatasetProviderRegistry registry;
    private final DifyAppClient client;
    private final JdbcTemplate jdbc;

    public DifyDataPushController(DatasetReadinessService service, AgentDataResponseFactory factory,
                                  AgentDataAuditService audit, DatasetProviderRegistry registry,
                                  DifyAppClient client, JdbcTemplate jdbc) {
        this.service = service;
        this.factory = factory;
        this.audit = audit;
        this.registry = registry;
        this.client = client;
        this.jdbc = jdbc;
    }

    /**
     * 推送一次 readiness + market.bars 切片。
     *
     * @param market       市场，默认 a_share
     * @param asOf         点时时刻，缺省取当前时刻
     * @param analysisDate 市场本地日，缺省取 asOf 的日期部分
     * @param symbol       证券代码，默认 600000
     * @return {@code {code:200,data:{runId,status,summary,datasetsJson,payloadLength}}}
     */
    @SaCheckPermission("quant:data:readiness")
    @Operation(summary = "推送 readiness + market.bars 切片到 Dify 工作流")
    @PostMapping("/workflow/data-push")
    public R<Map<String, Object>> push(@RequestParam(defaultValue = "a_share") String market,
                                       @RequestParam(required = false) String asOf,
                                       @RequestParam(required = false) String analysisDate,
                                       @RequestParam(defaultValue = "600000") String symbol) {
        String effectiveAsOf = blank(asOf) ? Instant.now().toString() : asOf;
        String effectiveDate = blank(analysisDate)
            ? effectiveAsOf.substring(0, Math.min(10, effectiveAsOf.length())) : analysisDate;

        List<DatasetReadinessService.Item> items =
            service.checkAll(null, market, effectiveAsOf, effectiveDate);
        Map<String, Object> readiness = factory.readiness(effectiveAsOf, effectiveDate,
            audit.membership(jdbc), items, Instant.now());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("dataStatus", readiness.get("dataStatus"));
        payload.put("asOf", readiness.get("asOf"));
        payload.put("analysisDate", readiness.get("analysisDate"));
        // D0 envelope 把 26 行放在 data.datasets 下；Dify code 节点按顶层 datasets 解析，这里摊平
        Object flat = readiness.get("data") instanceof Map<?, ?> m ? m.get("datasets") : null;
        payload.put("datasets", flat == null ? List.of() : flat);
        payload.put("marketBars", barsSlice(market, symbol, effectiveAsOf, effectiveDate));

        String payloadJson;
        try {
            payloadJson = JSON.writeValueAsString(payload);
        } catch (RuntimeException ex) {
            return R.fail(500, "payload 序列化失败：" + ex.getClass().getSimpleName());
        }

        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("payload_json", payloadJson);
        inputs.put("market", market);
        inputs.put("analysisDate", effectiveDate);

        DifyResult result;
        try {
            result = client.invoke(DifyAppType.WORKFLOW, DifyRequest.ofInputs(inputs, "qpf-agent-r26"));
        } catch (RuntimeException ex) {
            log.warn("Dify 推送失败：market={}，payloadLen={}，error={}",
                market, payloadJson.length(), ex.getClass().getSimpleName());
            return R.fail(502, "Dify 推送失败：" + ex.getMessage());
        }
        if (result == null) {
            return R.fail(502, "Dify 返回空结果");
        }

        Map<String, Object> outputs = result.getOutputs() == null ? Map.of() : result.getOutputs();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("runId", result.getTaskId());
        data.put("status", "succeeded");
        data.put("summary", outputs.get("summary"));
        data.put("datasetsJson", outputs.get("datasets"));
        data.put("payloadLength", payloadJson.length());
        data.put("datasetCount", items.size());
        log.info("Dify 推送完成：runId={}，payloadLen={}，datasets={}",
            result.getTaskId(), payloadJson.length(), items.size());
        return R.ok(data);
    }

    /** market.bars 切片：NOT_READY 时返回 null 与理由，不伪造。 */
    private Map<String, Object> barsSlice(String market, String symbol, String asOf, String analysisDate) {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            ProviderSlice slice = registry.get("market.bars")
                .load(new AgentDataRequest("market.bars", market, symbol, asOf, analysisDate));
            out.put("status", slice.dataStatus());
            out.put("data", slice.data());
        } catch (RuntimeException ex) {
            out.put("status", "NOT_READY");
            out.put("data", null);
            out.put("reason", ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
        return out;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
