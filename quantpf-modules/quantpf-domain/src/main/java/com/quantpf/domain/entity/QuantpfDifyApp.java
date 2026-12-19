package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Dify 应用配置实体（对应表 {@code quantpf_dify_app}）。
 *
 * <p>一行 = 一个「本系统要调用的 Dify 应用」。密钥只存引用（{@code env:NAME} / {@code file:/path}），
 * 明文永不入库。</p>
 *
 * @author QuantPF
 */
@Data
@TableName("quantpf_dify_app")
public class QuantpfDifyApp implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 应用编码，与 DifyAppType.code 对齐 */
    private String appCode;

    /** 应用名称（与 Dify 一致） */
    private String appName;

    /** Dify mode：chat/agent-chat/advanced-chat/workflow/completion */
    private String appMode;

    /** 对方地址（含端口与 /v1） */
    private String baseUrl;

    /** 密钥引用：env:NAME 或 file:绝对路径（POSIX {@code /x} 与 Windows {@code C:/x} 均合法） */
    private String apiKeyRef;

    /** 密钥后 4 位提示 */
    private String apiKeyHint;

    /** Y 启用 / N 停用 */
    private String enabled;

    /** 读超时（毫秒） */
    private Integer timeoutMs;

    /** 使用方：QPF / TA */
    private String usageScope;

    /** 方向：OUT 我方出站 / IN 对方入站 */
    private String direction;

    /** 最近一次自检时间 */
    private LocalDateTime lastProbeAt;

    /** 自检结果 OK/FAIL */
    private String lastProbeStatus;

    /** 自检结果摘要（脱敏） */
    private String lastProbeMessage;

    private String remark;

    private Long createBy;
    private LocalDateTime createTime;
    private Long updateBy;
    private LocalDateTime updateTime;

    /** 0 正常 / 2 删除 */
    private String delFlag;
}
