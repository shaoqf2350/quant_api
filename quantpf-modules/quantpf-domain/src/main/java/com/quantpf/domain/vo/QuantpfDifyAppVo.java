package com.quantpf.domain.vo;

import com.quantpf.domain.entity.QuantpfDifyApp;
import io.github.linpeilie.annotations.AutoMapper;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Dify 应用配置视图对象。
 *
 * <p>出参**永不包含明文 KEY**：{@code apiKeyRef} 原样返回（{@code env:NAME} 可见，值不可见），
 * 另给 {@code apiKeyHint}（后 4 位）便于辨识。</p>
 *
 * @author QuantPF
 */
@Data
@AutoMapper(target = QuantpfDifyApp.class)
public class QuantpfDifyAppVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long pkId;
    private String appCode;
    private String appName;
    private String appMode;
    private String baseUrl;
    private String apiKeyRef;
    private String apiKeyHint;
    private String enabled;
    private Integer timeoutMs;
    private String usageScope;
    private String direction;
    private LocalDateTime lastProbeAt;
    private String lastProbeStatus;
    private String lastProbeMessage;
    private String remark;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    private Long updateBy;
}
