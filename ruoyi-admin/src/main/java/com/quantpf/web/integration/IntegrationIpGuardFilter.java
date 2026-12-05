package com.quantpf.web.integration;

import com.quantpf.web.integration.IntegrationErrorWriter;
import tools.jackson.databind.json.JsonMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 机器接口来源 IP 白名单（详设 §5.7 第 4 条、§4.4 403 {@code AUTH_IP_DENIED}）。
 *
 * <p><b>只读</b> {@code getRemoteAddr()} 与请求头：不解析 body、不读 multipart、不查库。
 * 拒绝时直接用契约 envelope（禁止返回本项目通用 {@code R} 体）。</p>
 *
 * <p>转发头（{@code X-Forwarded-For}）只用于 WARN 展示，<b>不作为</b>判定依据——
 * 该头可被伪造，判定一律以 socket 对端地址为准。</p>
 *
 * <p>与阶段 3 的 {@code /api/quant/agent/data/v1/**} 共用同一个过滤器与同一份配置，
 * 不得再写第二套。</p>
 *
 * @author QuantPF
 */
public class IntegrationIpGuardFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(IntegrationIpGuardFilter.class);

    private final List<Rule> rules;
    private final IntegrationErrorWriter errors;
    private final JsonMapper json = JsonMapper.builder().build();

    public IntegrationIpGuardFilter(IntegrationGuardProperties properties, IntegrationErrorWriter errors) {
        this.rules = compile(properties.normalized());
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String remote = canonical(request.getRemoteAddr());
        if (rules.isEmpty() || !allowed(remote)) {
            deny(request, response, remote);
            return;
        }
        chain.doFilter(request, response);
    }

    private void deny(HttpServletRequest request, HttpServletResponse response, String remote)
        throws IOException {
        String requestId = request.getHeader("X-Request-Id");
        ResponseEntity<Map<String, Object>> entity =
            errors.write(403, schemaVersionOf(request.getRequestURI()), "AUTH_IP_DENIED",
                "来源 IP 不在白名单", false, requestId);
        LOG.warn("机器接口来源 IP 被拒：remoteAddr={}，path={}，requestId={}，xff(不可信)={}",
            remote, request.getRequestURI(), requestId, request.getHeader("X-Forwarded-For"));
        response.setStatus(403);
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getOutputStream().write(json.writeValueAsBytes(entity.getBody()));
    }

    /**
     * 同一过滤器服务两类契约：AGENT-DATA 的失败体必须带 {@code schemaVersion}，
     * 旧机器接口（4A/4B）不带。按路径前缀区分，不改变旧行为。
     *
     * @param path 请求路径
     * @return 非空时写入 {@code schemaVersion} 顶层字段
     */
    static String schemaVersionOf(String path) {
        return path != null && path.startsWith(AgentDataPaths.BASE) ? AgentDataPaths.SCHEMA_VERSION : null;
    }

    private boolean allowed(String remote) {
        for (Rule rule : rules) {
            if (rule.matches(remote)) {
                return true;
            }
        }
        return false;
    }

    private static List<Rule> compile(List<String> entries) {
        List<Rule> compiled = new ArrayList<>();
        for (String entry : entries) {
            Rule rule = Rule.of(entry);
            if (rule != null) {
                compiled.add(rule);
            }
        }
        return compiled;
    }

    /** 规范化：去方括号、小写；IP 字面量统一成 {@link InetAddress} 的标准形态。 */
    static String canonical(String value) {
        if (value == null) {
            return "";
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.startsWith("[") && v.endsWith("]")) {
            v = v.substring(1, v.length() - 1);
        }
        if (v.isEmpty()) {
            return "";
        }
        try {
            if (v.indexOf(':') >= 0 || v.matches("[0-9.]+")) {
                return InetAddress.getByName(v).getHostAddress().toLowerCase(Locale.ROOT);
            }
        } catch (Exception ignored) {
            // 非法字面量按原文比较，交给白名单判定
        }
        return v;
    }

    /** 单条白名单：纯地址或 IPv4 CIDR。 */
    record Rule(String address, long network, int prefix) {

        static Rule of(String entry) {
            if (entry == null || entry.isBlank()) {
                return null;
            }
            if (entry.indexOf('/') < 0) {
                return new Rule(canonical(entry), 0L, -1);
            }
            String[] parts = entry.split("/");
            if (parts.length != 2) {
                return null;
            }
            try {
                return new Rule(canonical(parts[0]), ipv4ToLong(parts[0]), Integer.parseInt(parts[1]));
            } catch (RuntimeException ex) {
                return null;
            }
        }

        boolean matches(String remote) {
            if (prefix < 0) {
                return address.equals(remote);
            }
            try {
                long value = ipv4ToLong(remote);
                long mask = prefix == 0 ? 0L : (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
                return (value & mask) == (network & mask);
            } catch (RuntimeException ex) {
                return false;
            }
        }

        private static long ipv4ToLong(String value) {
            String[] octets = value.split("\\.");
            if (octets.length != 4) {
                throw new IllegalArgumentException("not ipv4");
            }
            long result = 0;
            for (String octet : octets) {
                int part = Integer.parseInt(octet);
                if (part < 0 || part > 255) {
                    throw new IllegalArgumentException("bad octet");
                }
                result = (result << 8) | part;
            }
            return result & 0xFFFFFFFFL;
        }
    }
}