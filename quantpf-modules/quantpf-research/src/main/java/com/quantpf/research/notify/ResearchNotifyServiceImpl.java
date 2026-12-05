package com.quantpf.research.notify;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.quantpf.domain.entity.ResearchCard;
import com.quantpf.domain.entity.ResearchNotifyRecord;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.enums.NotifyBizType;
import com.quantpf.domain.enums.NotifyChannel;
import com.quantpf.domain.enums.NotifySendStatus;
import com.quantpf.domain.persistence.mapper.ResearchCardMapper;
import com.quantpf.domain.persistence.mapper.ResearchNotifyRecordMapper;
import com.quantpf.domain.persistence.mapper.ResearchTaskMapper;
import com.quantpf.research.config.ResearchProperties;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.utils.SpringUtils;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 研究通知服务实现（《详设_2 代码落地指导文档》§1.5-⑯，决策 J3）。
 *
 * <p>渠道解析：{@code quantpf.research.notify.channels} CSV → NotifyChannel 枚举，非法值忽略 + log.warn。
 * SSE 经底座消息推送工具（ruoyi-common-push PushHelper，反射调用避免 research 模块反向依赖底座推送包，
 * 底座不在类路径/未启用时降级 SKIPPED 留痕 + log.warn，不许编译失败）；
 * EMAIL 依赖 mail.enabled 且底座未提供 MailUtils 静态发送工具（grep 确认仅 MailBuilder），
 * 一期该渠道一律 SKIPPED 留痕。</p>
 *
 * <p>每个「渠道 × 接收人」逐条写 notify_record（PENDING → SENT/FAILED/SKIPPED + error_message + sent_at），
 * 批量 insert；<strong>整个 send 方法 try-catch 包裹——通知失败绝不影响主流程</strong>。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResearchNotifyServiceImpl implements ResearchNotifyService {

    /** 底座消息推送工具类（ruoyi-common-push，反射调用，缺失时降级） */
    private static final String PUSH_HELPER_CLASS = "org.dromara.common.push.helper.PushHelper";

    /** 无接收人时的留痕哨兵值（receiver_id 列 NOT NULL） */
    private static final long NO_RECEIVER = 0L;

    private final ResearchProperties researchProperties;
    private final ResearchNotifyRecordMapper notifyRecordMapper;
    private final ResearchTaskMapper taskMapper;
    private final ResearchCardMapper cardMapper;
    private final Snowflake snowflake;

    @Override
    public void send(NotifyBizType bizType, Long bizId, String title, String contentSummary,
                     String contentRef, List<Long> receiverIds) {
        try {
            doSend(bizType, bizId, title, contentSummary, contentRef, receiverIds);
        } catch (Exception e) {
            // 通知失败绝不影响主流程（详设文档 §2.3）
            log.error("研究通知发送异常（主流程不受影响）：bizType={}，bizId={}，title={}", bizType, bizId, title, e);
        }
    }

    @Override
    public void sendToCreator(NotifyBizType bizType, Long bizId, String title, String contentSummary,
                              String contentRef, Long fallbackReceiverId) {
        try {
            Long creator = resolveCreator(bizType, bizId);
            Long receiver = creator != null ? creator : fallbackReceiverId;
            if (receiver == null) {
                // 仍为空：SKIPPED 留痕（receiver_id NOT NULL，用哨兵值 0 记录"无接收人"）
                log.warn("通知无接收人（createBy 与兜底均为空），SKIPPED 留痕：bizType={}，bizId={}", bizType, bizId);
                writeRecord(bizType, bizId, NotifyChannel.SSE, NO_RECEIVER, title, contentSummary, contentRef,
                    NotifySendStatus.SKIPPED, "无接收人：对象创建人与兜底接收人均缺失");
                return;
            }
            send(bizType, bizId, title, contentSummary, contentRef, List.of(receiver));
        } catch (Exception e) {
            log.error("研究通知（发送创建人）异常（主流程不受影响）：bizType={}，bizId={}", bizType, bizId, e);
        }
    }

    private void doSend(NotifyBizType bizType, Long bizId, String title, String contentSummary,
                        String contentRef, List<Long> receiverIds) {
        if (bizType == null || bizId == null) {
            log.warn("通知参数不完整（bizType/bizId 为空），忽略发送");
            return;
        }
        if (receiverIds == null || receiverIds.isEmpty()) {
            log.warn("通知接收人为空，忽略发送：bizType={}，bizId={}", bizType, bizId);
            return;
        }
        List<NotifyChannel> channels = resolveChannels();
        if (channels.isEmpty()) {
            log.warn("通知渠道配置为空/全部非法，全部 SKIPPED 留痕：bizType={}，bizId={}", bizType, bizId);
        }
        Set<Long> receivers = new LinkedHashSet<>(receiverIds);
        receivers.remove(null);
        List<ResearchNotifyRecord> records = new ArrayList<>();
        for (Long receiver : receivers) {
            if (channels.isEmpty()) {
                records.add(buildRecord(bizType, bizId, NotifyChannel.SSE, receiver, title, contentSummary,
                    contentRef, NotifySendStatus.SKIPPED, "未配置有效通知渠道"));
                continue;
            }
            for (NotifyChannel channel : channels) {
                SendOutcome outcome = dispatch(channel, receiver, title, contentSummary, contentRef);
                records.add(buildRecord(bizType, bizId, channel, receiver, title, contentSummary,
                    contentRef, outcome.status(), outcome.errorMessage()));
            }
        }
        if (!records.isEmpty()) {
            notifyRecordMapper.insertBatch(records);
        }
        long sent = records.stream().filter(r -> NotifySendStatus.SENT.name().equals(r.getSendStatus())).count();
        log.info("研究通知发送完成：bizType={}，bizId={}，receivers={}，records={}，sent={}，failed={}，skipped={}",
            bizType, bizId, receivers.size(), records.size(), sent,
            records.stream().filter(r -> NotifySendStatus.FAILED.name().equals(r.getSendStatus())).count(),
            records.stream().filter(r -> NotifySendStatus.SKIPPED.name().equals(r.getSendStatus())).count());
    }

    /**
     * 渠道解析：CSV → NotifyChannel 枚举；非法值忽略 + log.warn（不许因配置错误崩溃）。
     */
    private List<NotifyChannel> resolveChannels() {
        String csv = researchProperties.getNotify().getChannels();
        List<NotifyChannel> channels = new ArrayList<>();
        if (StrUtil.isBlank(csv)) {
            return channels;
        }
        for (String raw : csv.split(",")) {
            String value = raw == null ? "" : raw.trim().toUpperCase();
            if (value.isEmpty()) {
                continue;
            }
            NotifyChannel matched = null;
            for (NotifyChannel channel : NotifyChannel.values()) {
                if (channel.name().equals(value)) {
                    matched = channel;
                    break;
                }
            }
            if (matched != null && !channels.contains(matched)) {
                channels.add(matched);
            } else if (matched == null) {
                log.warn("通知渠道配置值 [{}] 非法（须为 SSE/EMAIL），已忽略", raw);
            }
        }
        return channels;
    }

    /**
     * 按渠道分发；任何异常翻译为 FAILED，绝不外抛。
     */
    private SendOutcome dispatch(NotifyChannel channel, Long receiver, String title,
                                 String contentSummary, String contentRef) {
        try {
            return switch (channel) {
                case SSE -> sendSse(receiver, buildMessage(title, contentSummary, contentRef));
                case EMAIL -> sendEmail(receiver, title);
            };
        } catch (Exception e) {
            log.error("通知渠道分发异常：channel={}，receiverId={}", channel, receiver, e);
            return new SendOutcome(NotifySendStatus.FAILED, JsonSafe.truncate("渠道异常：" + e.getMessage(), 500));
        }
    }

    /**
     * SSE 站内推送：反射调用底座 PushHelper（message.enabled 关闭或底座缺失时 SKIPPED）。
     */
    private SendOutcome sendSse(Long receiver, String message) {
        try {
            Class<?> pushHelper = Class.forName(PUSH_HELPER_CLASS);
            Object enabled = pushHelper.getMethod("isEnabled").invoke(null);
            if (!Boolean.TRUE.equals(enabled)) {
                return new SendOutcome(NotifySendStatus.SKIPPED, "底座消息推送未启用（message.enabled=false）");
            }
            pushHelper.getMethod("sendMessage", Long.class, String.class).invoke(null, receiver, message);
            return new SendOutcome(NotifySendStatus.SENT, null);
        } catch (ClassNotFoundException e) {
            log.warn("底座消息推送工具（PushHelper）不在类路径，SSE 通知降级为仅落记录");
            return new SendOutcome(NotifySendStatus.SKIPPED, "底座消息推送工具不可用");
        } catch (Exception e) {
            return new SendOutcome(NotifySendStatus.FAILED, JsonSafe.truncate("SSE 推送失败：" + e.getMessage(), 500));
        }
    }

    /**
     * EMAIL 渠道：mail.enabled 未开启或底座未提供 MailUtils 静态发送工具时 SKIPPED 留痕（一期不接邮件）。
     */
    private SendOutcome sendEmail(Long receiver, String title) {
        Boolean mailEnabled = Boolean.FALSE;
        try {
            mailEnabled = SpringUtils.getProperty("mail.enabled", Boolean.class, Boolean.FALSE);
        } catch (Exception e) {
            log.debug("读取 mail.enabled 配置失败，按未启用处理：{}", e.getMessage());
        }
        if (!Boolean.TRUE.equals(mailEnabled)) {
            return new SendOutcome(NotifySendStatus.SKIPPED, "邮件渠道未启用（mail.enabled=false）");
        }
        // 底座 ruoyi-common-mail 仅提供 MailBuilder（需接收人邮箱地址），无 MailUtils 用户寻址链路；
        // 一期不解析 sys_user 邮箱，SKIPPED 留痕（详设文档 §1.5-⑯：未启用渠道 SKIPPED 并留痕）
        log.warn("邮件渠道已启用但底座未提供 MailUtils/用户邮箱解析链路，EMAIL 通知 SKIPPED：receiverId={}，title={}", receiver, title);
        return new SendOutcome(NotifySendStatus.SKIPPED, "底座未提供邮件发送工具（MailUtils 缺失），一期暂缓");
    }

    /**
     * 创建人解析：TASK_COMPLETED → 任务 createBy；REVIEW_PENDING/CARD_EXPIRING → 卡片 createBy；其余返回 null。
     */
    private Long resolveCreator(NotifyBizType bizType, Long bizId) {
        try {
            if (bizType == NotifyBizType.TASK_COMPLETED) {
                ResearchTask task = taskMapper.selectById(bizId);
                return task == null ? null : task.getCreateBy();
            }
            if (bizType == NotifyBizType.REVIEW_PENDING || bizType == NotifyBizType.CARD_EXPIRING) {
                ResearchCard card = cardMapper.selectById(bizId);
                return card == null ? null : card.getCreateBy();
            }
        } catch (Exception e) {
            log.warn("解析对象创建人失败（走兜底接收人）：bizType={}，bizId={}，err={}", bizType, bizId, e.getMessage());
        }
        return null;
    }

    private String buildMessage(String title, String contentSummary, String contentRef) {
        StringBuilder sb = new StringBuilder();
        sb.append("【QuantPF 研究】").append(StrUtil.blankToDefault(title, "研究通知"));
        if (StrUtil.isNotBlank(contentSummary)) {
            sb.append('\n').append(contentSummary);
        }
        if (StrUtil.isNotBlank(contentRef)) {
            sb.append("\n详情: ").append(contentRef);
        }
        return sb.toString();
    }

    private ResearchNotifyRecord buildRecord(NotifyBizType bizType, Long bizId, NotifyChannel channel, Long receiverId,
                                             String title, String contentSummary, String contentRef,
                                             NotifySendStatus sendStatus, String errorMessage) {
        ResearchNotifyRecord record = new ResearchNotifyRecord();
        record.setPkId(snowflake.nextId());
        record.setBizType(bizType.name());
        record.setBizId(bizId);
        record.setChannel(channel.name());
        record.setReceiverId(receiverId);
        record.setTitle(JsonSafe.truncate(StrUtil.blankToDefault(title, "研究通知"), 255));
        record.setContentSummary(JsonSafe.truncate(contentSummary, 1000));
        record.setContentRef(JsonSafe.truncate(contentRef, 255));
        record.setSendStatus(sendStatus.name());
        record.setErrorMessage(JsonSafe.truncate(errorMessage, 500));
        record.setSentAt(sendStatus == NotifySendStatus.SENT ? LocalDateTime.now() : null);
        record.setCreateBy(AuditUsers.currentUserOrNull());
        return record;
    }

    /**
     * 单条 SKIPPED 留痕直写（无接收人兜底路径）。
     */
    private void writeRecord(NotifyBizType bizType, Long bizId, NotifyChannel channel, Long receiverId,
                             String title, String contentSummary, String contentRef,
                             NotifySendStatus sendStatus, String errorMessage) {
        try {
            notifyRecordMapper.insert(buildRecord(bizType, bizId, channel, receiverId,
                title, contentSummary, contentRef, sendStatus, errorMessage));
        } catch (Exception e) {
            log.error("通知留痕写入失败（主流程不受影响）：bizType={}，bizId={}", bizType, bizId, e);
        }
    }

    /**
     * 单渠道发送结果。
     */
    private record SendOutcome(NotifySendStatus status, String errorMessage) {
    }
}
