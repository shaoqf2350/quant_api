package com.quantpf.research.ta.ops;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * TA-2/3/4 出站配置（详设 §5.4、IMPL-2.10）。
 *
 * <p>fail-closed：{@code baseUrl} 或 {@code keyId} 为空时只打 WARN，调用一律
 * 503 {@code UNAVAILABLE}；<b>禁止</b>回退 localhost、禁止明文地址。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "quantpf.research.seminar.ta.ops")
public class TaOpsProperties {

    private static final Logger LOG = LoggerFactory.getLogger(TaOpsProperties.class);

    /** 总开关（默认关闭）。 */
    private boolean enabled;

    /** TA 基址，如 {@code https://ta.example.com}；空则 fail-closed。 */
    private String baseUrl = "";

    /** PS_TA 作用域密钥标识；空则 fail-closed。 */
    private String keyId = "";

    /** 连接超时（契约 15 秒）。 */
    private Duration connectTimeout = Duration.ofSeconds(15);

    /** 读取超时（契约 60 秒；TA-2 同步 15 秒，此处留余量）。 */
    private Duration readTimeout = Duration.ofSeconds(60);

    /** 我方登记给 TA 的 provider（subject 六列兜底用）。 */
    private String provider = "tradingagents";

    /** 我方登记给 TA 的 environment（subject 六列兜底用）。 */
    private String environment = "test";

    /** 启动自检：缺配置只 WARN，不阻断启动（调用期 fail-closed）。 */
    @PostConstruct
    public void warnIfIncomplete() {
        if (baseUrl == null || baseUrl.isBlank() || keyId == null || keyId.isBlank()) {
            LOG.warn("TA-2/3/4 出站未配置：baseUrl 或 keyId 为空，调用将一律返回 503 UNAVAILABLE（fail-closed）");
        }
        if (baseUrl != null && baseUrl.toLowerCase().startsWith("http://")) {
            LOG.warn("TA-2/3/4 出站基址为明文 http://，生产环境禁止");
        }
    }

    /** 是否具备出站条件。 */
    public boolean usable() {
        return baseUrl != null && !baseUrl.isBlank() && keyId != null && !keyId.isBlank();
    }
}