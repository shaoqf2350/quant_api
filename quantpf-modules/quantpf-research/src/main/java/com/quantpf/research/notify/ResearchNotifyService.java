package com.quantpf.research.notify;

import com.quantpf.domain.enums.NotifyBizType;

import java.util.List;

/**
 * 研究通知服务（《详设_2 代码落地指导文档》§1.5-⑯、§2.3 ResearchNotifyService，决策 J3）。
 *
 * <p>按配置渠道（quantpf.research.notify.channels，SSE/EMAIL）策略分发，
 * 逐条写 {@code quantpf_research_notify_record} 审计。<strong>通知失败绝不影响主流程</strong>；
 * 通知不携带未脱敏敏感数据。</p>
 *
 * <p>本接口为 C1/C2 共享契约：FQN 与方法签名保持稳定，不得随意变更。</p>
 *
 * @author QuantPF
 */
public interface ResearchNotifyService {

    /**
     * 向指定接收人按配置渠道发送通知并逐条落 quantpf_research_notify_record。
     *
     * @param bizType        业务类型（TASK_COMPLETED/REVIEW_PENDING/...）
     * @param bizId          业务对象主键（task/card/handoff/brief…）
     * @param title          通知标题
     * @param contentSummary 内容摘要（脱敏，≤1000 字符）
     * @param contentRef     跳转路由或消息ID（如 /quant/research/task?pkId=…）
     * @param receiverIds    接收人ID列表（sys_user.user_id；空列表时不发送仅告警）
     */
    void send(NotifyBizType bizType, Long bizId, String title, String contentSummary, String contentRef, List<Long> receiverIds);

    /**
     * 发给任务/对象创建人（createBy 为空时用 fallbackReceiverId，仍为空则 SKIPPED 留痕）。
     *
     * @param bizType        业务类型
     * @param bizId          业务对象主键
     * @param title          通知标题
     * @param contentSummary 内容摘要（脱敏）
     * @param contentRef     跳转路由或消息ID
     * @param fallbackReceiverId 创建人缺失时的兜底接收人（可空）
     */
    void sendToCreator(NotifyBizType bizType, Long bizId, String title, String contentSummary, String contentRef, Long fallbackReceiverId);
}
