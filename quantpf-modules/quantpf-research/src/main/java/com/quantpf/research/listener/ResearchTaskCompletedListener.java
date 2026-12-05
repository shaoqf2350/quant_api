package com.quantpf.research.listener;

import com.quantpf.domain.enums.NotifyBizType;
import com.quantpf.domain.enums.ResearchTaskStatus;
import com.quantpf.domain.event.ResearchTaskCompletedEvent;
import com.quantpf.research.notify.ResearchNotifyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 研究任务完成事件监听器（《详设_2 代码落地指导文档》§2.7-26：任务完成按 notify_channels 推送）。
 *
 * <p>AFTER_COMMIT 消费（事务回滚不泄漏通知）；无事务上下文时 fallback 直接执行。
 * 通知动作全部委托 {@link ResearchNotifyService}（内部逐条落 notify_record，失败不外抛）：
 * COMPLETED/FAILED → TASK_COMPLETED；NEEDS_REVIEW → REVIEW_PENDING（待人工复核语义）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResearchTaskCompletedListener {

    /** 任务详情跳转路由模板（点击通知直达详情页，详设文档 §1.5-⑯ content_ref） */
    private static final String TASK_ROUTE = "/quant/research/task?pkId=";

    private final ResearchNotifyService notifyService;
    private final com.quantpf.domain.persistence.mapper.ResearchTaskMapper taskMapper;

    /**
     * 任务终态/待复核通知（sendToCreator：发任务创建人，createBy 为空走 SKIPPED 留痕）。
     *
     * @param event 任务完成事件（taskId/taskCode/status）
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTaskCompleted(ResearchTaskCompletedEvent event) {
        if (event == null || event.getTaskId() == null) {
            log.warn("收到空的任务完成事件，忽略");
            return;
        }
        try {
            String statusText = ResearchTaskStatus.descOf(event.getStatus());
            boolean needsReview = ResearchTaskStatus.NEEDS_REVIEW.name().equals(event.getStatus());
            NotifyBizType bizType = needsReview ? NotifyBizType.REVIEW_PENDING : NotifyBizType.TASK_COMPLETED;
            String title = needsReview
                ? "研究任务待人工复核"
                : "研究任务" + statusText;
            String summary = "任务 " + event.getTaskCode() + " 当前状态：" + statusText
                + (needsReview ? "。AI 草稿未通过校验或需人工确认，请在详情页查看逐项校验结果" : "");
            var task = taskMapper.selectById(event.getTaskId());
            notifyService.sendToCreator(bizType, event.getTaskId(), title, summary,
                TASK_ROUTE + event.getTaskId(), task == null ? null : task.getCreateBy());
            log.info("任务完成事件已处理通知分发：taskId={}，taskCode={}，status={}，bizType={}",
                event.getTaskId(), event.getTaskCode(), event.getStatus(), bizType);
        } catch (Exception e) {
            // 通知属旁路：监听器异常不向事件发布方传播
            log.error("任务完成事件通知分发异常（不影响任务终态）：taskId={}，taskCode={}",
                event.getTaskId(), event.getTaskCode(), e);
        }
    }
}
