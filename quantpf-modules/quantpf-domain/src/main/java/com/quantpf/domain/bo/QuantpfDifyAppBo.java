package com.quantpf.domain.bo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * Dify 应用配置入参。
 *
 * <p>安全约束（与设计 §4.3 一致）：</p>
 * <ul>
 *   <li>{@code apiKeyRef} 只允许 {@code env:NAME} 或 {@code file:/path}，禁止明文；</li>
 *   <li>{@code baseUrl} 只允许 http(s)，且拒绝元数据地址与 file://。</li>
 * </ul>
 *
 * @author QuantPF
 */
@Data
public class QuantpfDifyAppBo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long pkId;

    @NotBlank(message = "应用编码不能为空")
    @Size(max = 32, message = "应用编码长度不能超过 32")
    private String appCode;

    @NotBlank(message = "应用名称不能为空")
    @Size(max = 64, message = "应用名称长度不能超过 64")
    private String appName;

    @NotBlank(message = "应用类型不能为空")
    private String appMode;

    @NotBlank(message = "服务地址不能为空")
    @Pattern(regexp = "^https?://[^\\s]+$", message = "服务地址必须以 http:// 或 https:// 开头")
    @Size(max = 255, message = "服务地址长度不能超过 255")
    private String baseUrl;

    /**
     * 密钥引用：{@code env:NAME} 或 {@code file:绝对路径}。
     *
     * <p>Windows 下绝对路径形如 {@code file:C:/Users/x/keys/a.key}（盘符不是 {@code /} 开头），
     * 若只匹配 {@code file:/} 会把合法配置判为非法，故同时接受 {@code /}、{@code X:/}、{@code X:\} 三种开头。</p>
     */
    @NotBlank(message = "密钥引用不能为空")
    @Pattern(regexp = "^(env:[A-Z0-9_]+|file:(?:/[^\\s]+|[A-Za-z]:[\\\\/][^\\s]+))$",
        message = "密钥引用只能是 env:NAME 或 file:绝对路径（file:/path 或 file:C:/path）")
    private String apiKeyRef;

    @Size(max = 32, message = "密钥提示长度不能超过 32")
    private String apiKeyHint;

    private String enabled;

    private Integer timeoutMs;

    private String usageScope;

    private String direction;

    @Size(max = 255, message = "备注长度不能超过 255")
    private String remark;
}
