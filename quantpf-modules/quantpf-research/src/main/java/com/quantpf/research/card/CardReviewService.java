package com.quantpf.research.card;

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.baomidou.lock.LockInfo;
import com.baomidou.lock.LockTemplate;
import com.baomidou.lock.executor.RedissonLockExecutor;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.quantpf.domain.bo.ReviewCommandBo;
import com.quantpf.domain.entity.CandidateHandoff;
import com.quantpf.domain.entity.ResearchCard;
import com.quantpf.domain.entity.ResearchReview;
import com.quantpf.domain.enums.CardStatus;
import com.quantpf.domain.enums.HandoffStatus;
import com.quantpf.domain.enums.NotifyBizType;
import com.quantpf.domain.enums.ReviewAction;
import com.quantpf.domain.enums.ReviewTargetType;
import com.quantpf.domain.persistence.mapper.ResearchCardMapper;
import com.quantpf.domain.persistence.mapper.ResearchReviewMapper;
import com.quantpf.research.handoff.ICandidateHandoffService;
import com.quantpf.research.json.ResearchJson;
import com.quantpf.research.notify.ResearchNotifyService;
import com.quantpf.research.support.AuditUsers;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 研究卡人工审核/覆盖服务（《详设_2 落地指导》§2.1.2 命令模式 / §2.3 CardReviewService，详设2 §18.2）。
 *
 * <p>统一入口：Lock4j 互斥锁（lock:card:{pkId}，30s）→ targetVersion 乐观锁比对（不一致
 * QPF-RESEARCH-004，HTTP 语义 409）→ ReviewAction 分派 → 状态转移一律走
 * {@link CardStatus#canTransitionTo}（非法迁移 QPF-RESEARCH-003）→ 每动作写 ResearchReview
 * （理由必填、reviewer_id 必留痕）。锁内编程式事务（TransactionTemplate）保证提交先于解锁，
 * 并发审核不会读到未提交的旧版本。</p>
 *
 * <p>OVERRIDE 白名单铁律：仅 research_status（且目标仅限 DEFERRED）/remark/valid_until 可覆盖；
 * 越权字段（授权/质量/风控/Paper 门禁等）抛 ServiceException 并 log.warn 审计留痕；
 * override_expiry 必填。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
public class CardReviewService {

    /** 状态非法迁移错误码（附录 B） */
    private static final String ERR_ILLEGAL_TRANSITION = "QPF-RESEARCH-003";
    /** 审核版本冲突错误码（附录 B，HTTP 语义 409） */
    private static final String ERR_VERSION_CONFLICT = "QPF-RESEARCH-004";
    /** 审核互斥锁键前缀（详设落地指导 §1.7：Lock4j lock:card:{pkId}） */
    private static final String LOCK_KEY_PREFIX = "lock:card:";
    /** 锁过期毫秒（30s TTL） */
    private static final long LOCK_EXPIRE_MS = 30_000L;
    /** 锁获取等待毫秒 */
    private static final long LOCK_ACQUIRE_TIMEOUT_MS = 3_000L;
    /** OVERRIDE 白名单字段（归一化小写：research_status 仅限 DEFERRED、remark、valid_until） */
    private static final Set<String> OVERRIDE_WHITELIST =
        Set.of("research_status", "researchstatus", "remark", "valid_until", "validuntil");

    private final ResearchCardMapper cardMapper;
    private final ResearchReviewMapper reviewMapper;
    private final ICandidateHandoffService handoffService;
    private final ResearchNotifyService notifyService;
    private final LockTemplate lockTemplate;
    private final Snowflake snowflake;
    private final TransactionTemplate transactionTemplate;

    public CardReviewService(ResearchCardMapper cardMapper,
                             ResearchReviewMapper reviewMapper,
                             ICandidateHandoffService handoffService,
                             ResearchNotifyService notifyService,
                             LockTemplate lockTemplate,
                             Snowflake snowflake,
                             PlatformTransactionManager transactionManager) {
        this.cardMapper = cardMapper;
        this.reviewMapper = reviewMapper;
        this.handoffService = handoffService;
        this.notifyService = notifyService;
        this.lockTemplate = lockTemplate;
        this.snowflake = snowflake;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 审核统一入口：锁 → 乐观锁比对 → 动作分派 → 事务提交 → 解锁。
     *
     * @param pkId 研究卡主键
     * @param bo   审核命令（动作+理由+targetVersion 必填）
     */
    public void review(Long pkId, ReviewCommandBo bo) {
        if (pkId == null) {
            throw new ServiceException("研究卡主键不能为空");
        }
        if (bo == null) {
            throw new ServiceException("审核命令不能为空");
        }
        // 服务入口精确鉴权，防止绕过 Controller 或持任一审核权限执行所有动作。
        checkReviewPermission(bo.getReviewAction());
        LockInfo lockInfo = lockTemplate.lock(LOCK_KEY_PREFIX + pkId, LOCK_EXPIRE_MS,
            LOCK_ACQUIRE_TIMEOUT_MS, RedissonLockExecutor.class);
        if (lockInfo == null) {
            throw new ServiceException("该研究卡正在被其他审核人处理，请稍后刷新重试（" + ERR_VERSION_CONFLICT + " 语义）");
        }
        try {
            transactionTemplate.executeWithoutResult(status -> dispatchReview(pkId, bo));
        } finally {
            lockTemplate.releaseLock(lockInfo);
        }
    }

    /**
     * 事务内审核分派：加载卡片 → 乐观锁比对 → ReviewAction 分派。
     */
    private void dispatchReview(Long pkId, ReviewCommandBo bo) {
        ResearchCard card = cardMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ResearchCard>()
            .eq(ResearchCard::getPkId, pkId).last("FOR UPDATE"));
        if (card == null) {
            throw new ServiceException("研究卡不存在，pkId=" + pkId);
        }
        // 乐观锁：targetVersion 与当前 card_version 比对（不一致 409 语义，刷新后重审）
        if (bo.getTargetVersion() == null || !bo.getTargetVersion().equals(card.getCardVersion())) {
            log.warn("审核版本冲突（{}），cardId={}，提交版本={}，当前版本={}",
                ERR_VERSION_CONFLICT, pkId, bo.getTargetVersion(), card.getCardVersion());
            throw new ServiceException(ERR_VERSION_CONFLICT + " 审核版本冲突：卡片已更新至 v"
                + card.getCardVersion() + "，请刷新后重审", 409);
        }
        ResearchCard latest = cardMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ResearchCard>()
            .eq(ResearchCard::getCardCode, card.getCardCode()).orderByDesc(ResearchCard::getCardVersion).last("LIMIT 1"));
        if (latest == null || !java.util.Objects.equals(latest.getPkId(), card.getPkId())) {
            throw new ServiceException(ERR_VERSION_CONFLICT + " 仅可审核最新卡片版本，请刷新重试", 409);
        }
        if (StrUtil.isBlank(bo.getReason())) {
            throw new ServiceException("审核理由必填（V5 §14.6 留痕）");
        }
        Long reviewerId = AuditUsers.currentUserOrNull();
        if (reviewerId == null) {
            throw new ServiceException("无法识别审核人，请登录后重试");
        }
        ReviewAction action = parseAction(bo.getReviewAction());
        log.info("审核动作开始，cardId={}，cardCode={}，cardVersion={}，action={}，reviewerId={}",
            pkId, card.getCardCode(), card.getCardVersion(), action, reviewerId);

        switch (action) {
            case CONFIRM -> confirm(card, bo, reviewerId);
            case REJECT -> reject(card, bo, reviewerId);
            case DEFER -> defer(card, bo, reviewerId);
            case REQUEST_MORE -> requestMore(card, bo, reviewerId);
            case OVERRIDE -> override(card, bo, reviewerId);
            case EXPIRE -> expire(card, bo, reviewerId);
            default -> throw new ServiceException("不支持的审核动作：" + bo.getReviewAction());
        }
    }

    /**
     * CONFIRM：DRAFT/PENDING_REVIEW → APPROVED，写审核记录，幂等创建交接 +
     * 发布 ResearchCandidateReadyEvent（在交接服务内），通知模块创建人。
     */
    private void confirm(ResearchCard card, ReviewCommandBo bo, Long reviewerId) {
        handoffService.assertReviewable(card);
        transitionTo(card, CardStatus.APPROVED);
        insertReview(card, bo, ReviewAction.CONFIRM, reviewerId, null);

        CandidateHandoff handoff = handoffService.createHandoff(
            card.getPkId(), card.getCardVersion(), card.getAssessmentId(), card.getCardCode());
        if (handoff != null && HandoffStatus.HANDED_OFF.name().equals(handoff.getStatus())) {
            notifyQuietly(NotifyBizType.TASK_COMPLETED, card.getPkId(),
                "研究卡已批准并交接",
                "研究卡 " + card.getCardCode() + " v" + card.getCardVersion() + " 已批准，交接 " + handoff.getHandoffCode()
                    + " 已创建（结论：" + StrUtil.maxLength(StrUtil.nullToEmpty(card.getResearchConclusion()), 200) + "）",
                "/quant/research/card?pkId=" + card.getPkId(), reviewerId);
        } else if (handoff != null && HandoffStatus.HANDOFF_PENDING.name().equals(handoff.getStatus())) {
            notifyQuietly(NotifyBizType.TASK_COMPLETED, card.getPkId(), "研究卡已批准，等待交接回执",
                "研究卡 " + card.getCardCode() + " 已批准，交接记录 " + handoff.getHandoffCode()
                    + " 处于待交接状态；尚未收到模块三回执", "/quant/research/card?pkId=" + card.getPkId(), reviewerId);
        } else if (handoff != null) {
            throw new ServiceException("研究基础在交接时失效：" + handoff.getRejectReason());
        } else {
            throw new ServiceException("未能生成交接记录，审核未生效");
        }
    }

    /**
     * REJECT：→ REJECTED（终态），写审核记录。
     */
    private void reject(ResearchCard card, ReviewCommandBo bo, Long reviewerId) {
        transitionTo(card, CardStatus.REJECTED);
        insertReview(card, bo, ReviewAction.REJECT, reviewerId, null);
    }

    /**
     * DEFER：→ DEFERRED，defer_until/defer_condition 必填校验，写审核记录。
     */
    private void defer(ResearchCard card, ReviewCommandBo bo, Long reviewerId) {
        if (bo.getDeferUntil() == null) {
            throw new ServiceException("暂缓必须填写复核时间（defer_until）");
        }
        if (StrUtil.isBlank(bo.getDeferCondition())) {
            throw new ServiceException("暂缓必须填写复核条件（defer_condition）");
        }
        transitionTo(card, CardStatus.DEFERRED);
        insertReview(card, bo, ReviewAction.DEFER, reviewerId, null);
    }

    /**
     * REQUEST_MORE：状态不变，写审核记录 + 通知创建人补充材料。
     */
    private void requestMore(ResearchCard card, ReviewCommandBo bo, Long reviewerId) {
        insertReview(card, bo, ReviewAction.REQUEST_MORE, reviewerId, null);
        notifyQuietly(NotifyBizType.REVIEW_PENDING, card.getPkId(),
            "研究卡要求补充材料",
            "研究卡 " + card.getCardCode() + " v" + card.getCardVersion() + " 审核要求补充："
                + StrUtil.maxLength(bo.getReason(), 200),
            "/quant/research/card?pkId=" + card.getPkId(), reviewerId);
    }

    /**
     * OVERRIDE：白名单字段覆盖（research_status 仅限 DEFERRED / remark / valid_until），
     * override_expiry 必填；越权字段拒绝并审计；前后值写入 review.override_fields。
     */
    private void override(ResearchCard card, ReviewCommandBo bo, Long reviewerId) {
        if (bo.getOverrideExpiry() == null) {
            throw new ServiceException("覆盖调整必须填写覆盖有效期（override_expiry）");
        }
        Map<String, Object> requested = ResearchJson.readMap(bo.getOverrideFields());
        if (requested.isEmpty()) {
            throw new ServiceException("覆盖调整必须提供 override_fields（JSON 对象）");
        }

        Map<String, Object> beforeAfter = new LinkedHashMap<>();
        String newStatus = null;
        String newRemark = null;
        LocalDateTime newValidUntil = null;
        for (Map.Entry<String, Object> entry : requested.entrySet()) {
            String field = entry.getKey() == null ? "" : entry.getKey().trim().toLowerCase(Locale.ROOT);
            Object value = entry.getValue();
            if (!OVERRIDE_WHITELIST.contains(field)) {
                // 越权字段（授权/质量/风控/Paper 门禁等）：拒绝并审计留痕
                log.warn("OVERRIDE 越权字段被拒绝（审计），cardId={}，reviewerId={}，field={}，value={}",
                    card.getPkId(), reviewerId, entry.getKey(), value);
                throw new ServiceException("覆盖字段越权被拒绝：" + entry.getKey()
                    + "（白名单仅 research_status=DEFERRED/remark/valid_until，不得突破授权/质量/风控/Paper 门禁）");
            }
            switch (field) {
                case "research_status", "researchstatus" -> {
                    String target = value == null ? null : String.valueOf(value).trim().toUpperCase(Locale.ROOT);
                    if (!CardStatus.DEFERRED.name().equals(target)) {
                        log.warn("OVERRIDE research_status 非 DEFERRED 被拒绝（审计），cardId={}，reviewerId={}，target={}",
                            card.getPkId(), reviewerId, target);
                        throw new ServiceException("OVERRIDE 的 research_status 仅允许 DEFERRED，收到：" + target);
                    }
                    beforeAfter.put("research_status",
                        Map.of("before", StrUtil.nullToEmpty(card.getResearchStatus()), "after", target));
                    newStatus = target;
                }
                case "remark" -> {
                    String remark = value == null ? null : StrUtil.maxLength(String.valueOf(value), 480);
                    beforeAfter.put("remark",
                        Map.of("before", StrUtil.nullToEmpty(card.getRemark()), "after", StrUtil.nullToEmpty(remark)));
                    newRemark = remark;
                }
                case "valid_until", "validuntil" -> {
                    LocalDateTime parsed = parseDateTime(value);
                    if (parsed == null) {
                        throw new ServiceException("valid_until 格式非法（期望 ISO 或 yyyy-MM-dd HH:mm:ss）：" + value);
                    }
                    beforeAfter.put("valid_until", Map.of(
                        "before", card.getValidUntil() == null ? "" : card.getValidUntil().toString(),
                        "after", parsed.toString()));
                    newValidUntil = parsed;
                }
                default -> throw new ServiceException("覆盖字段越权被拒绝：" + entry.getKey());
            }
        }

        // 状态覆盖须走转移表校验（如 APPROVED→DEFERRED 非法：APPROVED 仅可走向过期/失效）
        if (newStatus != null) {
            transitionTo(card, CardStatus.DEFERRED);
        }
        LambdaUpdateWrapper<ResearchCard> update = new LambdaUpdateWrapper<ResearchCard>()
            .eq(ResearchCard::getPkId, card.getPkId())
            .set(newRemark != null, ResearchCard::getRemark, newRemark)
            .set(newValidUntil != null, ResearchCard::getValidUntil, newValidUntil)
            .set(ResearchCard::getUpdateBy, reviewerId);
        update.eq(ResearchCard::getCardVersion, card.getCardVersion())
            .eq(ResearchCard::getResearchStatus, card.getResearchStatus());
        if (cardMapper.update(null, update) != 1) throw new ServiceException(ERR_VERSION_CONFLICT + " 覆盖并发冲突", 409);
        insertReview(card, bo, ReviewAction.OVERRIDE, reviewerId, ResearchJson.toJson(beforeAfter));
        log.info("OVERRIDE 覆盖完成（审计），cardId={}，reviewerId={}，覆盖字段={}，overrideExpiry={}",
            card.getPkId(), reviewerId, beforeAfter.keySet(), bo.getOverrideExpiry());
    }

    /**
     * EXPIRE：到期处理 → EXPIRED（终态），写审核记录。
     */
    private void expire(ResearchCard card, ReviewCommandBo bo, Long reviewerId) {
        transitionTo(card, CardStatus.EXPIRED);
        insertReview(card, bo, ReviewAction.EXPIRE, reviewerId, null);
    }

    /**
     * 状态转移：一律走 {@link CardStatus#canTransitionTo}；DRAFT 审核动作经合法两跳
     * （DRAFT→PENDING_REVIEW→目标态，转移表不允许 DRAFT 直达 APPROVED/REJECTED/DEFERRED），
     * 落库仅持久化目标态；非法迁移抛 QPF-RESEARCH-003。
     */
    private void transitionTo(ResearchCard card, CardStatus target) {
        CardStatus current = parseStatus(card.getResearchStatus());
        boolean legal = current.canTransitionTo(target);
        if (!legal && current == CardStatus.DRAFT
            && CardStatus.DRAFT.canTransitionTo(CardStatus.PENDING_REVIEW)
            && CardStatus.PENDING_REVIEW.canTransitionTo(target)) {
            // 合法两跳路径（DRAFT 先视为提交待审再审决），转移表逐跳校验通过
            log.info("状态两跳迁移，cardId={}，{} → PENDING_REVIEW → {}", card.getPkId(), current, target);
            legal = true;
        }
        if (!legal) {
            log.warn("状态非法迁移被拒绝（{}），cardId={}，{} → {}", ERR_ILLEGAL_TRANSITION, card.getPkId(), current, target);
            throw new ServiceException(ERR_ILLEGAL_TRANSITION + " 状态非法迁移：" + current.name() + " → " + target.name());
        }
        int changed = cardMapper.update(null, new LambdaUpdateWrapper<ResearchCard>()
            .eq(ResearchCard::getPkId, card.getPkId())
            .eq(ResearchCard::getCardVersion, card.getCardVersion())
            // 乐观锁二次防线：并发下状态已被他人变更时更新 0 行并报错
            .eq(ResearchCard::getResearchStatus, current.name())
            .set(ResearchCard::getResearchStatus, target.name())
            .set(ResearchCard::getUpdateBy, AuditUsers.currentUserOrNull()));
        if (changed != 1) throw new ServiceException(ERR_VERSION_CONFLICT + " 研究卡状态并发冲突，请刷新重试", 409);
        card.setResearchStatus(target.name());
        log.info("研究卡状态迁移，cardId={}，cardCode={}，{} → {}", card.getPkId(), card.getCardCode(), current, target);
    }

    /**
     * 写审核记录（每动作必留痕：理由/版本/审核人/时间；OVERRIDE 附前后值 JSON）。
     */
    private void insertReview(ResearchCard card, ReviewCommandBo bo, ReviewAction action,
                              Long reviewerId, String overrideBeforeAfter) {
        ResearchReview review = new ResearchReview();
        review.setPkId(snowflake.nextId());
        review.setTargetType(ReviewTargetType.CARD.name());
        review.setTargetId(card.getPkId());
        review.setTargetVersion(bo.getTargetVersion());
        review.setReviewAction(action.name());
        review.setReason(StrUtil.maxLength(bo.getReason(), 990));
        review.setOverrideFields(overrideBeforeAfter);
        review.setOverrideExpiry(bo.getOverrideExpiry());
        review.setDeferUntil(bo.getDeferUntil());
        review.setDeferCondition(bo.getDeferCondition());
        review.setReviewerId(reviewerId);
        review.setReviewedAt(LocalDateTime.now());
        review.setCreateBy(reviewerId);
        reviewMapper.insert(review);
    }

    /**
     * 通知静默发送：通知失败不回滚审核事务（仅告警留痕）。
     */
    private void notifyQuietly(NotifyBizType bizType, Long bizId, String title,
                               String summary, String contentRef, Long fallbackReceiverId) {
        try {
            notifyService.sendToCreator(bizType, bizId, title, summary, contentRef, fallbackReceiverId);
        } catch (Exception e) {
            log.error("审核通知发送失败（不影响审核结果），bizType={}，bizId={}", bizType, bizId, e);
        }
    }

    /** 使用既有菜单权限；补充材料属于暂缓，过期终止属于拒绝，禁止任意 OR 放行。 */
    void checkReviewPermission(String rawAction) {
        ReviewAction action = parseAction(rawAction);
        String permission = switch (action) {
            case CONFIRM -> "quant:research:card:confirm";
            case REJECT, EXPIRE -> "quant:research:card:reject";
            case DEFER, REQUEST_MORE -> "quant:research:card:defer";
            case OVERRIDE -> "quant:research:card:override";
        };
        StpUtil.checkPermission(permission);
    }

    private ReviewAction parseAction(String raw) {
        if (StrUtil.isBlank(raw)) {
            throw new ServiceException("审核动作不能为空");
        }
        try {
            return ReviewAction.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ServiceException("非法审核动作：" + raw);
        }
    }

    private CardStatus parseStatus(String raw) {
        if (StrUtil.isBlank(raw)) {
            throw new ServiceException(ERR_ILLEGAL_TRANSITION + " 研究卡状态缺失，无法审核");
        }
        try {
            return CardStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ServiceException(ERR_ILLEGAL_TRANSITION + " 研究卡状态非法：" + raw);
        }
    }

    /**
     * 日期解析（ISO_LOCAL_DATE_TIME 或 yyyy-MM-dd HH:mm:ss）；非法返回 null。
     */
    private LocalDateTime parseDateTime(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDateTime.parse(text.replace(' ', 'T'));
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
