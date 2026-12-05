package com.quantpf.research.brief;

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.quantpf.domain.entity.AiResearchDraft;
import com.quantpf.domain.entity.DataRawSnapshot;
import com.quantpf.domain.entity.EventEvidence;
import com.quantpf.domain.entity.ResearchNewsBrief;
import com.quantpf.domain.entity.ResearchReview;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.enums.BriefCategory;
import com.quantpf.domain.enums.BriefGenerationType;
import com.quantpf.domain.enums.BriefPublishStatus;
import com.quantpf.domain.enums.BriefValidationStatus;
import com.quantpf.domain.enums.ReviewAction;
import com.quantpf.domain.enums.ReviewTargetType;
import com.quantpf.domain.event.BriefPublishedEvent;
import com.quantpf.domain.persistence.mapper.DataRawSnapshotMapper;
import com.quantpf.domain.persistence.mapper.EventEvidenceMapper;
import com.quantpf.domain.persistence.mapper.ResearchNewsBriefMapper;
import com.quantpf.domain.persistence.mapper.ResearchReviewMapper;
import com.quantpf.domain.vo.ResearchNewsBriefVo;
import com.quantpf.research.config.ResearchProperties;
import com.quantpf.research.json.ResearchJson;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.springframework.beans.BeanUtils;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 每日速递服务实现（《详设_2 代码落地指导文档》§1.5-⑰ / §2.3 NewsBriefService / §2.7 场景 23-25）。
 *
 * <p>核心铁律：<strong>AI 不得自创"参考链接"</strong>——reference_links 每个 url 必须命中材料侧
 * 已采集记录（{@code quantpf_data_raw_snapshot.raw_content_reference/external_id/snapshot_id} 或
 * {@code quantpf_event_evidence.source_ref}），发现虚构链接即 validation FAILED
 * （QPF-RESEARCH-008）且不得发布；校验通过才可 PUBLISHED；撤回理由必填写 ResearchReview 留痕；
 * 无 brief:publish 权限的普通用户分页强制只见 PUBLISHED（场景 25）。</p>
 *
 * <p>发号委托 {@link NewsCodeGenerator}（Redis 发号，DB 降级）；uk_news_code 冲突换新号重试一次
 * （场景 24：Redis 不可用降级后编码仍唯一）。发布成功发布 {@link BriefPublishedEvent}
 * （AFTER_COMMIT 监听器负责 BRIEF_PUBLISHED 通知，通知失败不影响发布）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NewsBriefServiceImpl implements INewsBriefService {

    /** 速递校验失败错误码（附录 B：虚构链接/授权拦截，HTTP 语义 422） */
    private static final String ERR_VALIDATION_FAILED = "QPF-RESEARCH-008";
    /** 发布权限码（V1_20_0 种子；缺失时强制 publishStatus=PUBLISHED） */
    private static final String PERM_BRIEF_PUBLISH = "quant:research:brief:publish";
    /** 速递详情跳转路由（通知 content_ref） */
    private static final String BRIEF_ROUTE = "/quant/research/brief?pkId=";
    /** uk_news_code 冲突重试次数（发号降级场景兜底） */
    private static final int CODE_RETRY = 1;

    private final ResearchNewsBriefMapper briefMapper;
    private final ResearchReviewMapper reviewMapper;
    private final DataRawSnapshotMapper snapshotMapper;
    private final EventEvidenceMapper evidenceMapper;
    private final NewsCodeGenerator newsCodeGenerator;
    private final ResearchProperties researchProperties;
    private final ApplicationEventPublisher eventPublisher;
    private final Snowflake snowflake;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createFromDraft(ResearchTask task, AiResearchDraft draft, Map<String, Object> outputs) {
        if (task == null || draft == null || draft.getPkId() == null) {
            log.warn("速递创建参数不完整（task/draft 为空），跳过");
            return null;
        }
        // 幂等：同一草稿已生成过速递直接返回既有主键（不重复发号）
        ResearchNewsBrief existing = briefMapper.selectOne(new LambdaQueryWrapper<ResearchNewsBrief>()
            .eq(ResearchNewsBrief::getDraftId, draft.getPkId())
            .orderByAsc(ResearchNewsBrief::getPkId)
            .last("LIMIT 1"));
        if (existing != null) {
            log.info("速递已由该草稿生成过（幂等返回），draftId={}，briefId={}", draft.getPkId(), existing.getPkId());
            return existing.getPkId();
        }
        Map<String, Object> out = outputs == null ? Map.of() : outputs;
        String title = JsonSafe.truncate(firstNonBlank(JsonSafe.str(out.get("title")),
            JsonSafe.str(out.get("briefTitle"))), 255);
        String summary = JsonSafe.str(out.get("summary"));
        if (StrUtil.isBlank(summary)) {
            summary = draft.getSummary();
        }
        if (StrUtil.isBlank(title) && StrUtil.isBlank(summary)) {
            // 草稿缺失速递主体：不硬造速递（AI 输出一律 AI_DRAFT，宁缺毋滥）
            log.info("草稿无速递主体（标题+概览均空），跳过速递生成，taskId={}，draftId={}", task.getPkId(), draft.getPkId());
            return null;
        }

        ResearchNewsBrief brief = new ResearchNewsBrief();
        brief.setPkId(snowflake.nextId());
        brief.setBriefDate(resolveBriefDate(out, task));
        brief.setCategory(normalizeCategory(JsonSafe.str(out.get("category"))));
        brief.setTitle(StrUtil.blankToDefault(title, StrUtil.maxLength(StrUtil.nullToEmpty(summary), 250)));
        brief.setSummary(StrUtil.blankToDefault(summary, title));
        brief.setBackground(JsonSafe.str(out.get("background")));
        brief.setUserImpact(JsonSafe.str(out.get("userImpact")));
        // D级来源线索：仅观点/情绪标注，不得单独产生信号（V5 §5.1 D级边界，前端强制标注「观点线索（D级）」）
        brief.setCommunityDiscussion(JsonSafe.str(out.get("communityDiscussion")));
        brief.setInsight(JsonSafe.str(out.get("insight")));
        brief.setReferenceLinks(JsonSafe.toJson(out.get("referenceLinks")));
        brief.setTags(JsonSafe.truncate(JsonSafe.str(out.get("tags")), 500));
        brief.setSourceId(JsonSafe.toLong(out.get("sourceId")));
        brief.setSourceRef(JsonSafe.truncate(JsonSafe.str(out.get("sourceRef")), 255));
        brief.setMaterialId(firstNonNull(JsonSafe.toLong(out.get("materialId")), task.getSnapshotId()));
        brief.setResearchEventId(JsonSafe.toLong(out.get("researchEventId")));
        brief.setDraftId(draft.getPkId());
        brief.setGenerationType(BriefGenerationType.AI.name());
        brief.setValidationStatus(BriefValidationStatus.PENDING.name());
        brief.setPublishStatus(BriefPublishStatus.DRAFT.name());
        brief.setCreateBy(AuditUsers.currentUserOrNull());

        insertWithCodeRetry(brief);
        log.info("速递草稿已生成（AI_DRAFT，DRAFT/PENDING）：briefId={}，newsCode={}，taskId={}，draftId={}",
            brief.getPkId(), brief.getNewsCode(), task.getPkId(), draft.getPkId());

        // 场景 23：生成后立即执行引用链接真实性校验（虚构链接则 FAILED，不发布）
        try {
            validate(brief.getPkId());
        } catch (Exception e) {
            log.error("速递生成后校验异常（保持 PENDING，可人工重校验），briefId={}", brief.getPkId(), e);
        }
        return brief.getPkId();
    }

    /**
     * 发号 + 插入；uk_news_code 冲突（并发/降级取号撞号）换新号重试，超限抛出让调用方走失败处置。
     */
    private void insertWithCodeRetry(ResearchNewsBrief brief) {
        for (int attempt = 0; ; attempt++) {
            brief.setNewsCode(newsCodeGenerator.next(null));
            try {
                briefMapper.insert(brief);
                return;
            } catch (DuplicateKeyException e) {
                if (attempt >= CODE_RETRY) {
                    log.error("速递编码连续冲突（uk_news_code），briefId={}，lastCode={}", brief.getPkId(), brief.getNewsCode());
                    throw new ServiceException("速递编码发放冲突，请稍后重试");
                }
                log.warn("速递编码冲突换新号重试（uk_news_code 兜底），briefId={}，冲突码={}", brief.getPkId(), brief.getNewsCode());
                brief.setPkId(snowflake.nextId());
            }
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean validate(Long pkId) {
        ResearchNewsBrief brief = pkId == null ? null : briefMapper.selectById(pkId);
        if (brief == null) {
            throw new ServiceException("每日速递不存在，pkId=" + pkId);
        }
        List<String> urls = extractReferenceUrls(brief.getReferenceLinks());
        List<String> fabricated = new ArrayList<>();
        for (String url : urls) {
            if (!isKnownMaterialUrl(url)) {
                fabricated.add(url);
            }
        }
        boolean passed = fabricated.isEmpty();
        String remark;
        if (passed) {
            remark = urls.isEmpty()
                ? "链接真实性校验通过：无参考链接（仅概览性内容）"
                : "链接真实性校验通过：" + urls.size() + " 个参考链接均命中材料侧已采集记录";
        } else {
            // AI 自创参考链接：FAILED + QPF-RESEARCH-008，虚构清单留痕（不得发布）
            remark = ERR_VALIDATION_FAILED + " 参考链接真实性校验失败，虚构链接（未命中材料表原文 URL）："
                + JsonSafe.truncate(String.join("; ", fabricated), 400);
            log.warn("速递参考链接校验失败（{}），briefId={}，虚构链接数={}/{}",
                ERR_VALIDATION_FAILED, pkId, fabricated.size(), urls.size());
        }
        briefMapper.update(null, new LambdaUpdateWrapper<ResearchNewsBrief>()
            .eq(ResearchNewsBrief::getPkId, pkId)
            .set(ResearchNewsBrief::getValidationStatus,
                passed ? BriefValidationStatus.PASSED.name() : BriefValidationStatus.FAILED.name())
            .set(ResearchNewsBrief::getRemark, remark)
            .set(ResearchNewsBrief::getUpdateBy, AuditUsers.currentUserOrNull()));
        log.info("速递链接真实性校验完成：briefId={}，links={}，passed={}", pkId, urls.size(), passed);
        return passed;
    }

    /**
     * 解析 reference_links JSON 数组提取 url 列表（不可信输入：非数组/无 url 元素跳过）。
     */
    private List<String> extractReferenceUrls(String referenceLinks) {
        List<String> urls = new ArrayList<>();
        for (JsonNode node : ResearchJson.readArray(referenceLinks)) {
            String url = ResearchJson.text(node, "url");
            if (StrUtil.isBlank(url)) {
                url = ResearchJson.text(node, "sourceRef");
            }
            if (StrUtil.isNotBlank(url) && !urls.contains(url.trim())) {
                urls.add(url.trim());
            }
        }
        return urls;
    }

    /**
     * url 是否为材料侧已采集原文：命中 quantpf_data_raw_snapshot
     * （raw_content_reference/external_id/snapshot_id）或 quantpf_event_evidence.source_ref。
     */
    private boolean isKnownMaterialUrl(String url) {
        Long snapshotHits = snapshotMapper.selectCount(new LambdaQueryWrapper<DataRawSnapshot>()
            .eq(DataRawSnapshot::getRawContentReference, url)
            .or().eq(DataRawSnapshot::getExternalId, url)
            .or().eq(DataRawSnapshot::getSnapshotId, url));
        if (snapshotHits != null && snapshotHits > 0) {
            return true;
        }
        Long evidenceHits = evidenceMapper.selectCount(new LambdaQueryWrapper<EventEvidence>()
            .eq(EventEvidence::getSourceRef, url));
        return evidenceHits != null && evidenceHits > 0;
    }

    /**
     * 发布速递。
     *
     * <p><strong>注意：本方法不加 @Transactional</strong>——校验产生的 FAILED 状态必须独立落库，
     * 不能随发布失败一起回滚（场景 23：虚构链接 FAILED 留痕后拒绝发布）；发布本体是单语句
     * CAS 更新，事件监听器 fallbackExecution=true 支持无事务上下文。</p>
     */
    @Override
    public void publish(Long pkId) {
        ResearchNewsBrief brief = pkId == null ? null : briefMapper.selectById(pkId);
        if (brief == null) {
            throw new ServiceException("每日速递不存在，pkId=" + pkId);
        }
        if (BriefPublishStatus.PUBLISHED.name().equals(brief.getPublishStatus())) {
            log.info("速递已是 PUBLISHED（幂等返回），briefId={}，newsCode={}", pkId, brief.getNewsCode());
            return;
        }
        if (!BriefPublishStatus.DRAFT.name().equals(brief.getPublishStatus())) {
            throw new ServiceException("速递当前状态（" + BriefPublishStatus.descOf(brief.getPublishStatus())
                + "）不允许发布，仅草稿可发布");
        }
        // 校验未通过不得发布（publishRequireValidation 开启时强制；PENDING/FAILED 自动触发一次重校验）
        boolean requireValidation = researchProperties.getBrief() == null
            || researchProperties.getBrief().isPublishRequireValidation();
        boolean passed = BriefValidationStatus.PASSED.name().equals(brief.getValidationStatus());
        if (!passed && requireValidation) {
            passed = validate(pkId);
        }
        if (requireValidation && !passed) {
            throw new ServiceException(ERR_VALIDATION_FAILED + " 速递校验未通过（参考链接存在虚构或校验失败），不得发布，请修正后重试");
        }
        // CAS 条件更新防并发重复发布
        int updated = briefMapper.update(null, new LambdaUpdateWrapper<ResearchNewsBrief>()
            .eq(ResearchNewsBrief::getPkId, brief.getPkId())
            .eq(ResearchNewsBrief::getPublishStatus, BriefPublishStatus.DRAFT.name())
            .set(ResearchNewsBrief::getPublishStatus, BriefPublishStatus.PUBLISHED.name())
            .set(ResearchNewsBrief::getPublishedAt, LocalDateTime.now())
            .set(ResearchNewsBrief::getUpdateBy, AuditUsers.currentUserOrNull()));
        if (updated == 0) {
            throw new ServiceException("速递发布未生效（状态已被并发修改），请刷新后重试");
        }
        // 事务提交后触发 AFTER_COMMIT 监听（BriefPublishedEvent → BRIEF_PUBLISHED 通知）
        eventPublisher.publishEvent(new BriefPublishedEvent(brief.getPkId(), brief.getNewsCode()));
        log.info("速递已发布：briefId={}，newsCode={}", brief.getPkId(), brief.getNewsCode());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void withdraw(Long pkId, String reason) {
        ResearchNewsBrief brief = pkId == null ? null : briefMapper.selectById(pkId);
        if (brief == null) {
            throw new ServiceException("每日速递不存在，pkId=" + pkId);
        }
        if (BriefPublishStatus.WITHDRAWN.name().equals(brief.getPublishStatus())) {
            log.info("速递已是 WITHDRAWN（幂等返回），briefId={}", pkId);
            return;
        }
        if (!BriefPublishStatus.PUBLISHED.name().equals(brief.getPublishStatus())) {
            throw new ServiceException("仅已发布速递可撤回，当前状态：" + BriefPublishStatus.descOf(brief.getPublishStatus()));
        }
        if (StrUtil.isBlank(reason)) {
            throw new ServiceException("撤回理由必填（审计留痕要求）");
        }
        Long operatorId = AuditUsers.currentUserOrNull();
        if (operatorId == null) {
            throw new ServiceException("无法识别操作人，请登录后重试");
        }
        int updated = briefMapper.update(null, new LambdaUpdateWrapper<ResearchNewsBrief>()
            .eq(ResearchNewsBrief::getPkId, pkId)
            .eq(ResearchNewsBrief::getPublishStatus, BriefPublishStatus.PUBLISHED.name())
            .set(ResearchNewsBrief::getPublishStatus, BriefPublishStatus.WITHDRAWN.name())
            .set(ResearchNewsBrief::getUpdateBy, operatorId)
            .set(ResearchNewsBrief::getRemark, JsonSafe.truncate("撤回理由：" + reason.trim(), 480)));
        if (updated == 0) {
            throw new ServiceException("速递撤回未生效（状态已被并发修改），请刷新后重试");
        }
        // 撤回留痕写 ResearchReview（target_type=BRIEF；动作枚举受 CHECK 约束，取 REJECT 语义最贴近）
        ResearchReview review = new ResearchReview();
        review.setPkId(snowflake.nextId());
        review.setTargetType(ReviewTargetType.BRIEF.name());
        review.setTargetId(pkId);
        // target_version 列 NOT NULL；速递无版本概念，固定 1
        review.setTargetVersion(1);
        review.setReviewAction(ReviewAction.REJECT.name());
        review.setReason(JsonSafe.truncate("速递撤回：" + reason.trim(), 990));
        review.setReviewerId(operatorId);
        review.setReviewedAt(LocalDateTime.now());
        review.setCreateBy(operatorId);
        reviewMapper.insert(review);
        log.info("速递已撤回（留痕完成）：briefId={}，newsCode={}，operatorId={}", pkId, brief.getNewsCode(), operatorId);
    }

    @Override
    public PageResult<ResearchNewsBriefVo> queryPage(String briefDate, String category,
                                                     String publishStatus, PageQuery pageQuery) {
        // 场景 25：无 brief:publish 权限的普通用户强制只见 PUBLISHED
        String effectiveStatus = publishStatus;
        if (!hasPublishPermission()) {
            if (StrUtil.isNotBlank(effectiveStatus) && !BriefPublishStatus.PUBLISHED.name().equals(effectiveStatus)) {
                // 普通用户请求非 PUBLISHED 状态：返回空集（不泄漏草稿/撤回数据）
                return PageResult.build(List.of(), 0);
            }
            effectiveStatus = BriefPublishStatus.PUBLISHED.name();
        }
        LocalDate date = parseDate(briefDate);
        LambdaQueryWrapper<ResearchNewsBrief> wrapper = new LambdaQueryWrapper<ResearchNewsBrief>()
            .eq(date != null, ResearchNewsBrief::getBriefDate, date)
            .eq(StrUtil.isNotBlank(category), ResearchNewsBrief::getCategory, category)
            .eq(StrUtil.isNotBlank(effectiveStatus), ResearchNewsBrief::getPublishStatus, effectiveStatus)
            .orderByDesc(ResearchNewsBrief::getBriefDate)
            .orderByDesc(ResearchNewsBrief::getPkId);
        Page<ResearchNewsBriefVo> page = briefMapper.selectVoPage(pageQuery.build(), wrapper);
        List<ResearchNewsBriefVo> rows = page.getRecords();
        if (rows != null) {
            rows.forEach(this::fillTexts);
        }
        return PageResult.build(rows, page.getTotal());
    }

    @Override
    public ResearchNewsBriefVo queryById(Long pkId) {
        ResearchNewsBriefVo vo = pkId == null ? null : briefMapper.selectVoById(pkId);
        if (vo == null) {
            return null;
        }
        // 无发布权限用户不得查看非 PUBLISHED 详情（与分页同一防线）
        if (!hasPublishPermission() && !BriefPublishStatus.PUBLISHED.name().equals(vo.getPublishStatus())) {
            return null;
        }
        fillTexts(vo);
        return vo;
    }

    /**
     * 发布权限判定：无登录上下文（系统任务）按无权限处理；超管放行。任何异常降级 false（安全默认）。
     */
    private boolean hasPublishPermission() {
        try {
            return StpUtil.hasPermission(PERM_BRIEF_PUBLISH);
        } catch (Exception e) {
            log.debug("发布权限判定失败（按无权限处理）：{}", e.getMessage());
            return false;
        }
    }

    private void fillTexts(ResearchNewsBriefVo vo) {
        if (vo == null) {
            return;
        }
        vo.setCategoryText(BriefCategory.descOf(vo.getCategory()));
        vo.setGenerationTypeText(BriefGenerationType.descOf(vo.getGenerationType()));
        vo.setValidationStatusText(BriefValidationStatus.descOf(vo.getValidationStatus()));
        vo.setPublishStatusText(BriefPublishStatus.descOf(vo.getPublishStatus()));
    }

    /**
     * 速递日期解析：outputs.briefDate → task.asOfTime 当日 → 当前日期。
     */
    private LocalDate resolveBriefDate(Map<String, Object> outputs, ResearchTask task) {
        LocalDate parsed = parseDate(JsonSafe.str(outputs.get("briefDate")));
        if (parsed != null) {
            return parsed;
        }
        if (task.getAsOfTime() != null) {
            return task.getAsOfTime().toLocalDate();
        }
        return LocalDate.now();
    }

    /**
     * 分类归一化：非法/缺失回落 OTHER（字典 quant_research_brief_category 之外不落库）。
     */
    private String normalizeCategory(String raw) {
        if (StrUtil.isBlank(raw)) {
            return BriefCategory.OTHER.name();
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        for (BriefCategory item : BriefCategory.values()) {
            if (item.name().equals(upper)) {
                return upper;
            }
        }
        return BriefCategory.OTHER.name();
    }

    private LocalDate parseDate(String raw) {
        if (StrUtil.isBlank(raw)) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (Exception e) {
            log.debug("日期解析失败（忽略该过滤条件），value={}：{}", raw, e.getMessage());
            return null;
        }
    }

    private String firstNonBlank(String a, String b) {
        return StrUtil.isNotBlank(a) ? a : b;
    }

    private Long firstNonNull(Long a, Long b) {
        return a != null ? a : b;
    }
}
