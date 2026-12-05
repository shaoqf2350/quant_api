package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.research.data.spi.AgentDataAuditService;
import com.quantpf.research.data.spi.AgentDataResponseFactory;
import com.quantpf.research.data.spi.DatasetReadinessService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.dromara.common.core.domain.R;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据就绪视图（浏览器/后台只读入口，IMPL-2.32）。
 *
 * <p>浏览器不能调用机器契约 {@code POST /api/quant/agent/data/v1/readiness}：那条路径由
 * {@code IntegrationHmacFilter} 强制 HMAC，带 Admin-Token 也必然 401。因此这里提供一条
 * **后台只读**的等价入口，复用同一套 service/factory，保证 dataStatus 与 26 条 datasets 与 D0 同形。</p>
 *
 * <p>边界：本接口注册在 {@code /api/quant/data/**} 下，**不得**注册进 {@code /api/quant/agent/data/v1/**}；
 * agent 契约的 26 条 POST 集合保持不变（见 T01-7 / T06-1）。</p>
 *
 * @author QuantPF
 */
@Tag(name = "数据就绪", description = "26 项数据集就绪视图（后台只读，等价 D0）")
@Validated
@RestController
@RequestMapping("/api/quant/data")
public class QuantDataReadinessController {

    private final DatasetReadinessService service;
    private final AgentDataResponseFactory factory;
    private final AgentDataAuditService audit;
    private final JdbcTemplate jdbc;

    public QuantDataReadinessController(DatasetReadinessService service, AgentDataResponseFactory factory,
                                        AgentDataAuditService audit, JdbcTemplate jdbc) {
        this.service = service;
        this.factory = factory;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    /**
     * 26 项就绪视图（GET 只读）。
     *
     * @param market       市场，必填
     * @param asOf         点时时刻，必填
     * @param analysisDate 市场本地日，必填
     * @param datasets     可选子集，缺省为全部 26 项
     * @return {@code {code:200, data:{与 D0 同形}}}
     */
    @SaCheckPermission("quant:data:readiness")
    @Operation(summary = "26 项数据集就绪视图（后台只读）")
    @GetMapping("/readiness")
    public R<Map<String, Object>> readiness(@RequestParam String market,
                                            @RequestParam String asOf,
                                            @RequestParam String analysisDate,
                                            @RequestParam(required = false) List<String> datasets) {
        if (blank(market) || blank(asOf) || blank(analysisDate)) {
            return R.fail(400, "market / asOf / analysisDate 均为必填");
        }
        List<DatasetReadinessService.Item> items = service.checkAll(datasets, market, asOf, analysisDate);
        Map<String, Object> body = factory.readiness(asOf, analysisDate, audit.membership(jdbc), items,
            Instant.now());
        return R.ok(body);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}