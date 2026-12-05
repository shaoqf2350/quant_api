package com.quantpf.research.support;

import lombok.extern.slf4j.Slf4j;
import org.dromara.common.satoken.utils.LoginHelper;

/**
 * 审计用户静态工具（模块二统一取当前用户）。
 *
 * <p>包装 {@code LoginHelper.getUserId()}：定时任务、队列消费线程、事件监听器等
 * 无登录上下文场景下任何异常一律吞掉返回 {@code null}，严禁向调用方抛出或产生 NPE
 * （《详设_2 代码落地指导文档》§1.1.2：系统任务 create_by 为 NULL）。</p>
 *
 * <p>本类为 C1/C2 共享工具：FQN 与方法签名保持稳定，不得随意变更。</p>
 *
 * @author QuantPF
 */
@Slf4j
public final class AuditUsers {

    /** 无登录上下文（系统任务）时用于 Dify user 字段的脱敏标识 */
    private static final String SYSTEM_MASKED = "qpf-system";

    private AuditUsers() {
    }

    /**
     * 当前登录用户ID；无登录上下文（系统任务/异步线程/定时任务）或任何异常时返回 null。
     *
     * @return 用户ID或 null，永不抛异常
     */
    public static Long currentUserOrNull() {
        try {
            return LoginHelper.getUserId();
        } catch (Exception e) {
            // 无 Sa-Token 上下文属正常场景（队列消费/定时补偿），降级为系统身份
            log.debug("获取当前登录用户失败，按系统任务处理：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 脱敏用户标识（供 Dify 请求 user 字段，详设_2 §2.4：不传完整个人信息）。
     * <p>规则：{@code qpf-u-<首字符>***<末字符>}；无登录上下文返回 {@code qpf-system}。</p>
     *
     * @return 脱敏标识，永不为 null
     */
    public static String currentUserIdMasked() {
        Long userId = currentUserOrNull();
        if (userId == null) {
            return SYSTEM_MASKED;
        }
        String raw = String.valueOf(userId);
        if (raw.length() <= 2) {
            return "qpf-u-***";
        }
        return "qpf-u-" + raw.charAt(0) + "***" + raw.charAt(raw.length() - 1);
    }
}
