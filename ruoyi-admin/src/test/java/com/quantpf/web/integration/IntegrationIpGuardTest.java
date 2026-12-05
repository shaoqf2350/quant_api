package com.quantpf.web.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.ServletInputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 机器接口来源 IP 白名单（详设 §5.7 第 4 条、§4.4）。
 *
 * <p>不变量：fail-closed（空配置拒全部）、403 用契约 envelope、只读 {@code getRemoteAddr()}、
 * 绝不读 body/multipart。</p>
 */
class IntegrationIpGuardTest {

    private final IntegrationErrorWriter errors = new IntegrationErrorWriter();

    private static IntegrationGuardProperties properties(String... ips) {
        var properties = new IntegrationGuardProperties();
        properties.setAllowedIps(List.of(ips));
        return properties;
    }

    private static MockHttpServletRequest request(String remoteAddr) {
        var request = new MockHttpServletRequest("GET",
            "/api/quant/integration/dify/v1/reports/2026120402000000001/TAS-1");
        request.setRemoteAddr(remoteAddr);
        request.addHeader("X-Request-Id", "req-ip");
        return request;
    }

    private boolean passes(IntegrationGuardProperties properties, MockHttpServletRequest request,
                           MockHttpServletResponse response) throws Exception {
        var filter = new IntegrationIpGuardFilter(properties, errors);
        boolean[] called = {false};
        filter.doFilter(request, response, (req, res) -> called[0] = true);
        return called[0];
    }

    @Test
    @DisplayName("回环来源放行")
    void allowsLoopback() throws Exception {
        var response = new MockHttpServletResponse();
        assertTrue(passes(properties("127.0.0.1", "0:0:0:0:0:0:0:1"), request("127.0.0.1"), response));
        assertEquals(200, response.getStatus());
    }

    @Test
    @DisplayName("未登记来源 → 403 AUTH_IP_DENIED（契约 envelope，不是 R 体）")
    void deniesUnknownSource() throws Exception {
        var response = new MockHttpServletResponse();
        assertFalse(passes(properties("127.0.0.1"), request("10.1.2.3"), response));
        assertEquals(403, response.getStatus());
        String body = response.getContentAsString();
        assertTrue(body.contains("\"ok\":false"));
        assertTrue(body.contains("AUTH_IP_DENIED"));
        assertTrue(body.contains("\"retryable\":false"));
        assertEquals("no-store", response.getHeader("Cache-Control"));
    }

    @Test
    @DisplayName("fail-closed：白名单为空时连回环也拒绝")
    void emptyConfigDeniesAll() throws Exception {
        var response = new MockHttpServletResponse();
        assertFalse(passes(properties(), request("127.0.0.1"), response));
        assertEquals(403, response.getStatus());
    }

    @Test
    @DisplayName("IPv4 CIDR 生效")
    void supportsIpv4Cidr() throws Exception {
        var response = new MockHttpServletResponse();
        assertTrue(passes(properties("10.0.0.0/8"), request("10.1.2.3"), response));
        assertFalse(passes(properties("10.0.0.0/8"), request("11.1.2.3"), new MockHttpServletResponse()));
    }

    @Test
    @DisplayName("IPv6 形态归一（::1 与 0:0:0:0:0:0:0:1 等价）")
    void ipv6Normalized() throws Exception {
        var response = new MockHttpServletResponse();
        assertTrue(passes(properties("::1"), request("0:0:0:0:0:0:0:1"), response));
    }

    @Test
    @DisplayName("绝不读 body/multipart")
    void neverReadsBody() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/quant/integration/dify/v1/reports") {
            @Override
            public ServletInputStream getInputStream() {
                throw new UnsupportedOperationException("过滤器不得读取请求体");
            }
        };
        request.setRemoteAddr("127.0.0.1");
        assertTrue(passes(properties("127.0.0.1"), request, new MockHttpServletResponse()));
    }

    @Test
    @DisplayName("X-Forwarded-For 不作判定依据")
    void forwardedHeaderIsNotTrusted() throws Exception {
        var request = request("10.1.2.3");
        request.addHeader("X-Forwarded-For", "127.0.0.1");
        var response = new MockHttpServletResponse();
        assertFalse(passes(properties("127.0.0.1"), request, response), "伪造 XFF 不得放行");
        assertEquals(403, response.getStatus());
    }

    @Test
    @DisplayName("只含回环时启动判定为 loopbackOnly（供 WARN）")
    void loopbackOnlyFlag() {
        assertTrue(properties("127.0.0.1", "::1").loopbackOnly());
        assertFalse(properties("127.0.0.1", "8.166.139.65").loopbackOnly());
        assertEquals(List.of("a", "b"), IntegrationGuardProperties.split(" a , ,b "));
    }
}