package com.quantpf.research.listener;

import com.quantpf.domain.enums.NotifyBizType;
import com.quantpf.domain.event.BriefPublishedEvent;
import com.quantpf.research.notify.ResearchNotifyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 每日速递发布事件监听器（《详设_2 代码落地指导文档》§1.5-⑯/⑰、§2.7 场景 25）。
 *
 * <p>AFTER_COMMIT 消费（事务回滚不泄漏通知）；无事务上下文时 fallback 直接执行。
 * 通知委托 {@link ResearchNotifyService}（sendToCreator：BRIEF_PUBLISHED 类型无创建人解析分支，
 * 兜底发当前操作人；失败不外抛）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BriefPublishedListener {

    /** 速递页跳转路由（通知 content_ref，点击直达） */
    private static final String BRIEF_ROUTE = "/quant/research/brief?pkId=";

    private final ResearchNotifyService notifyService;

    /**
     * 速递发布通知（BRIEF_PUBLISHED；notify.on-events 已登记该事件类型）。
     *
     * @param event 速递发布事件（briefId/newsCode）
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBriefPublished(BriefPublishedEvent event) {
        if (event == null || event.getBriefId() == null) {
            log.warn("收到空的速递发布事件，忽略");
            return;
        }
        try {
            notifyService.sendToCreator(NotifyBizType.BRIEF_PUBLISHED, event.getBriefId(),
                "每日速递已发布",
                "速递 " + event.getNewsCode() + " 已发布，可在「每日速递」页查看",
                BRIEF_ROUTE + event.getBriefId(), null);
            log.info("速递发布事件已处理通知分发：briefId={}，newsCode={}", event.getBriefId(), event.getNewsCode());
        } catch (Exception e) {
            // 通知属旁路：监听器异常不向事件发布方传播
            log.error("速递发布事件通知分发异常（不影响发布结果）：briefId={}", event.getBriefId(), e);
        }
    }
}
