package com.quantpf.web.integration;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 入站来源 IP 白名单配置（详设 §5.7 第 4 条、§4.4）。
 *
 * <p>配置键 {@code quantpf.integration.allowed-ips}，逗号分隔，支持 IPv4/IPv6 与 IPv4 CIDR。
 * <b>fail-closed</b>：空配置拒绝一切来源；只含回环地址时启动 WARN。</p>
 *
 * @author QuantPF
 */
@Data
@Component
@ConfigurationProperties("quantpf.integration")
public class IntegrationGuardProperties {

    /** 允许调用机器接口的来源 IP（逗号分隔）。默认仅本机回环，供自测。 */
    private List<String> allowedIps = new ArrayList<>(List.of("127.0.0.1", "0:0:0:0:0:0:0:1"));

    /**
     * 规范化后的白名单条目（去空白、小写）。
     *
     * @return 条目列表
     */
    public List<String> normalized() {
        return allowedIps.stream()
            .filter(value -> value != null && !value.isBlank())
            .map(value -> value.trim().toLowerCase(Locale.ROOT))
            .toList();
    }

    /**
     * 是否只登记了回环地址（用于启动告警）。
     *
     * @return true=只含回环
     */
    public boolean loopbackOnly() {
        return normalized().stream().allMatch(IntegrationGuardProperties::loopback);
    }

    /**
     * 解析逗号分隔配置（Spring 已自动拆分，这里保留供直接构造使用）。
     *
     * @param raw 原始配置
     * @return 列表
     */
    public static List<String> split(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(",")).map(String::trim).filter(v -> !v.isEmpty()).toList();
    }

    static boolean loopback(String entry) {
        return "127.0.0.1".equals(entry) || "0:0:0:0:0:0:0:1".equals(entry) || "::1".equals(entry)
            || "localhost".equals(entry);
    }
}