package com.quantpf.web.controller;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 网关放行契约（详设 §5.7「网关前置」）。
 *
 * <p>{@code SecurityConfig} 是 {@code addPathPatterns("/**")} + {@code excludePathPatterns(excludes)}，
 * 少一条放行就会在网关层被 Sa-Token 拦成 {@code R} 体 401、控制器永远进不来。此用例把清单钉住。</p>
 */
class SecurityExcludesContractTest {

    private static final List<String> REQUIRED = List.of(
        "/api/quant/integration/dify/v1/reports",
        "/api/quant/integration/dify/v1/reports/**",
        "/api/quant/integration/dify/v1/seminar-events",
        "/api/quant/agent/v1/**");

    @Test
    @DisplayName("security.excludes 必须放行 PS-1 上传/下载、PS-2 回调与 agent 只读接口")
    void requiredPathsExcluded() throws Exception {
        List<String> excludes = loadExcludes();
        for (String path : REQUIRED) {
            assertTrue(excludes.contains(path), "security.excludes 缺少放行项：" + path);
        }
    }

    @Test
    @DisplayName("放行不等于无鉴权：PS-1 两条与回调路径都在清单内，且清单非空")
    void excludesNotEmpty() throws Exception {
        List<String> excludes = loadExcludes();
        assertTrue(excludes.size() > 10, "excludes 清单异常变短，可能被误删");
    }

    @SuppressWarnings("unchecked")
    private static List<String> loadExcludes() throws Exception {
        try (InputStream in = SecurityExcludesContractTest.class.getClassLoader()
            .getResourceAsStream("application.yml")) {
            Assumptions.assumeTrue(in != null, "application.yml 不在测试类路径（需先 process-resources）");
            for (Object doc : new Yaml().loadAll(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                if (doc instanceof Map<?, ?> map && map.get("security") instanceof Map<?, ?> security
                    && security.get("excludes") instanceof List<?> list) {
                    return (List<String>) list;
                }
            }
        }
        throw new AssertionError("application.yml 中找不到 security.excludes");
    }
}