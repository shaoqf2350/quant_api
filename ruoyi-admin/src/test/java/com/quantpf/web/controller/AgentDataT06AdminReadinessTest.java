package com.quantpf.web.controller;

import com.quantpf.research.data.spi.AgentDataAuditService;
import com.quantpf.research.data.spi.AgentDataResponseFactory;
import com.quantpf.research.data.spi.DatasetProviderRegistry;
import com.quantpf.research.data.spi.DatasetReadinessService;
import org.dromara.common.core.domain.R;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T06-1：后台只读 readiness 入口必须落在 {@code /api/quant/data/**}，不得侵入 agent 契约 26 条 POST 集合。
 *
 * <p>服务层全 mock，不连库；26 条集合由注解反射真实扫描得出，不做"常量对常量"的空断言。</p>
 */
class AgentDataT06AdminReadinessTest {

    private static Set<String> agentPostPaths() {
        Set<String> paths = new TreeSet<>();
        for (Class<?> type : List.of(AgentDataV1Controller.class, AgentDataV1DatasetController.class)) {
            RequestMapping classMapping = type.getAnnotation(RequestMapping.class);
            String base = classMapping == null ? "" : classMapping.value()[0];
            for (Method method : type.getDeclaredMethods()) {
                PostMapping mapping = method.getAnnotation(PostMapping.class);
                if (mapping != null) {
                    paths.add(base + mapping.value()[0]);
                }
            }
        }
        return paths;
    }

    private static String adminReadinessPath() {
        RequestMapping classMapping = QuantDataReadinessController.class.getAnnotation(RequestMapping.class);
        String base = classMapping == null ? "" : classMapping.value()[0];
        for (Method method : QuantDataReadinessController.class.getDeclaredMethods()) {
            GetMapping mapping = method.getAnnotation(GetMapping.class);
            if (mapping != null) {
                return base + mapping.value()[0];
            }
        }
        throw new IllegalStateException("QuantDataReadinessController 未声明 GET 映射");
    }

    @Test
    @DisplayName("T06-1a 后台 readiness 不在 agent 26 条集合内，集合仍为 26")
    void adminReadinessIsOutsideAgentContract() {
        Set<String> agentPaths = agentPostPaths();
        String adminPath = adminReadinessPath();

        assertEquals(DatasetProviderRegistry.ORDERED.size(), agentPaths.size(),
            "agent POST 集合必须与 registry 的 26 项一一对应，实际=" + agentPaths.size());
        assertFalse(agentPaths.contains(adminPath), "后台 readiness 不得注册进 agent 契约：" + adminPath);
        assertFalse(adminPath.startsWith("/api/quant/agent/data/v1"), "后台入口必须离开 agent 命名空间");
        assertTrue(adminPath.startsWith("/api/quant/data/"), "后台入口应落在 /api/quant/data/**");
        System.out.println("EVIDENCE-T06-1a ADMIN_PATH=" + adminPath + " AGENT_POST_PATHS=" + agentPaths.size()
            + " IN_AGENT_SET=false");
    }

    @Test
    @DisplayName("T06-1b 响应含 dataStatus 与 26 条 datasets（mock service，不连库）")
    void adminReadinessReturnsD0Shape() {
        List<DatasetReadinessService.Item> items = DatasetProviderRegistry.ORDERED.stream()
            .map(name -> new DatasetReadinessService.Item(name, "READY", null, null, 1L, null))
            .toList();
        var service = mock(DatasetReadinessService.class);
        var audit = mock(AgentDataAuditService.class);
        var jdbc = mock(JdbcTemplate.class);
        String asOf = "2026-12-05T00:00:00Z";
        String analysisDate = "2026-12-05";
        when(service.checkAll(any(), eq("a_share"), eq(asOf), eq(analysisDate))).thenReturn(items);
        when(audit.membership(any(JdbcTemplate.class))).thenReturn("ACTIVE");
        when(audit.membership(jdbc)).thenReturn("ACTIVE");

        var controller = new QuantDataReadinessController(service, new AgentDataResponseFactory(), audit, jdbc);
        R<Map<String, Object>> result = controller.readiness("a_share", asOf, analysisDate, null);

        assertEquals(200, result.getCode(), "R.code 必须为 200");
        Map<String, Object> body = result.getData();
        assertNotNull(body, "R.data 必须非空");
        assertNotNull(body.get("dataStatus"), "响应必须含 dataStatus");
        assertNotNull(body.get("schemaVersion"), "响应必须带 schemaVersion");
        Object data = body.get("data");
        assertTrue(data instanceof Map, "data 必须是对象");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> datasets = (List<Map<String, Object>>) ((Map<String, Object>) data).get("datasets");
        assertNotNull(datasets, "data.datasets 必须存在");
        assertEquals(DatasetProviderRegistry.ORDERED.size(), datasets.size(),
            "datasets 条数必须等于 registry 的 26 项，实际=" + datasets.size());
        for (Map<String, Object> row : datasets) {
            assertNotNull(row.get("name"), "每行必须带 name");
            assertNotNull(row.get("status"), "每行必须带 status");
        }
        Map<String, Object> probe = new LinkedHashMap<>();
        probe.put("dataStatus", body.get("dataStatus"));
        probe.put("datasets", datasets.size());
        System.out.println("EVIDENCE-T06-1b STATUS=DATA DATA_STATUS=" + probe.get("dataStatus")
            + " DATASETS=" + probe.get("datasets") + " MOCK_SERVICE=true");
    }
}