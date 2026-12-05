package com.quantpf.research.fact;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.quantpf.domain.bo.ClaimVerifyBo;
import com.quantpf.domain.entity.AiResearchDraft;
import com.quantpf.domain.entity.ResearchClaim;
import com.quantpf.domain.entity.ResearchEvidenceLink;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.enums.ClaimCertainty;
import com.quantpf.domain.enums.ClaimType;
import com.quantpf.domain.enums.ClaimVerificationMethod;
import com.quantpf.domain.enums.ClaimVerificationStatus;
import com.quantpf.domain.enums.EvidenceSourceType;
import com.quantpf.domain.enums.SupportLevel;
import com.quantpf.domain.event.FactRevisedEvent;
import com.quantpf.domain.persistence.mapper.ResearchClaimMapper;
import com.quantpf.domain.persistence.mapper.ResearchEvidenceLinkMapper;
import com.quantpf.domain.vo.ResearchClaimVo;
import com.quantpf.domain.vo.ResearchEvidenceLinkVo;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 事实主张服务（《详设_2 代码落地指导文档》§1.5-⑤/⑥、§2.3 ClaimVerificationService）。
 *
 * <p>铁律：claim <strong>只由 Spring Boot</strong> 从"校验通过的 draft.factCandidates"生成，
 * Dify/TA 无写权限（详设_2 §26.5）；事实状态推进唯一写入口为 {@link #verify}，
 * Dify 回调不得触发状态跳变。AI 输出的 certainty 仅为候选标记，非核验结论。</p>
 *
 * <p>DATA_DERIVED 路径（结构化数据确定性计算生成 claim）一期不实现，
 * 预留 {@code IDataDerivedClaimService} 接口位（见类尾注释）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClaimService {

    /** statement 列长度（VARCHAR(2000)，落库前截断） */
    private static final int STATEMENT_MAX = 2000;

    private final ResearchClaimMapper claimMapper;
    private final ResearchEvidenceLinkMapper evidenceLinkMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final FactMaterialAuthority materialAuthority;
    private final com.quantpf.domain.persistence.mapper.ResearchTaskMapper taskMapper;
    private final com.quantpf.domain.persistence.mapper.ResearchReviewMapper reviewMapper;
    private final Snowflake snowflake;

    /**
     * 从校验通过的 AI 草稿批量生成事实主张（PENDING_VERIFICATION）+ 证据关联（AI_EXTRACTED）。
     *
     * @param task     研究任务（非空）
     * @param draft    校验通过的 AI 草稿（非空）
     * @param thesisId 归属解释ID（可空，决策 J2 轻量关联）
     * @return 生成的 claim 主键列表（无候选时为空列表）
     */
    @Transactional(rollbackFor = Exception.class)
    public List<Long> createFromValidatedDraft(ResearchTask task, AiResearchDraft draft, Long thesisId) {
        List<Map<String, Object>> candidates = JsonSafe.listOfMaps(draft.getFactCandidates());
        if (candidates.isEmpty()) {
            log.info("草稿无事实候选，跳过 claim 生成，taskId={}，draftId={}", task.getPkId(), draft.getPkId());
            return List.of();
        }
        Long operator = AuditUsers.currentUserOrNull();
        List<ResearchClaim> claims = new ArrayList<>(candidates.size());
        List<ResearchEvidenceLink> links = new ArrayList<>(candidates.size());
        for (Map<String, Object> candidate : candidates) {
            String statement = JsonSafe.str(candidate, "statement");
            if (StrUtil.isBlank(statement)) {
                log.warn("事实候选缺少 statement，跳过该条（不放行不完整主张），taskId={}，draftId={}",
                    task.getPkId(), draft.getPkId());
                continue;
            }
            ResearchClaim claim = buildClaim(task, draft, thesisId, candidate, statement, operator);
            claims.add(claim);
            ResearchEvidenceLink link = buildEvidenceLink(claim, candidate, operator);
            if (link != null) {
                links.add(link);
            }
        }
        if (claims.isEmpty()) {
            log.info("事实候选均不完整（无有效 statement），未生成 claim，taskId={}，draftId={}",
                task.getPkId(), draft.getPkId());
            return List.of();
        }
        claimMapper.insertBatch(claims);
        if (!links.isEmpty()) {
            evidenceLinkMapper.insertBatch(links);
        }
        log.info("事实主张生成完成：taskId={}，draftId={}，claims={}，evidenceLinks={}，状态=PENDING_VERIFICATION",
            task.getPkId(), draft.getPkId(), claims.size(), links.size());
        return claims.stream().map(ResearchClaim::getPkId).toList();
    }

    /**
     * 人工核验（事实状态推进唯一写入口）：转移表校验 canTransitionTo，
     * 写 verifier_id / review_reason / method=HUMAN；REVISED/INVALIDATED 时发布 FactRevisedEvent 驱动失效传播。
     *
     * @param pkId 事实主张主键
     * @param bo   核验指令（目标状态 + 理由必填）
     */
    @Transactional(rollbackFor = Exception.class)
    public void verify(Long pkId, ClaimVerifyBo bo) {
        cn.dev33.satoken.stp.StpUtil.checkPermission("quant:research:claim:verify");
        if (bo == null || StrUtil.isBlank(bo.getReason())) throw new ServiceException("核验理由必填");
        Long verifierId = AuditUsers.currentUserOrNull();
        if (verifierId == null) throw new ServiceException("无法识别核验人，请先登录");
        ResearchClaim claim = claimMapper.selectOne(new LambdaQueryWrapper<ResearchClaim>()
            .eq(ResearchClaim::getPkId, pkId).last("FOR UPDATE"));
        if (claim == null) {
            throw new ServiceException("事实主张不存在（QPF-RESEARCH-010）");
        }
        if (bo.getTargetVersion() == null || !bo.getTargetVersion().equals(claim.getVersion())) {
            throw new ServiceException("事实核验版本冲突，请刷新重试", 409);
        }
        ClaimVerificationStatus target = parseStatus(bo.getVerificationStatus());
        ClaimVerificationStatus current = parseStatus(claim.getVerificationStatus());
        if (!current.canTransitionTo(target)) {
            throw new ServiceException(StrUtil.format(
                "事实核验状态非法迁移（QPF-RESEARCH-003）：{} → 不允许 → {}", current.getDesc(), target.getDesc()));
        }
        if (target == ClaimVerificationStatus.VERIFIED) {
            ResearchTask task = taskMapper.selectById(claim.getResearchTaskId());
            if (task == null) throw new ServiceException("事实所属任务不存在，无法核对研究时点");
            materialAuthority.assertVerifiedMetadata(claim, task.getAsOfTime());
        }
        int updated = claimMapper.update(null, new LambdaUpdateWrapper<ResearchClaim>()
            .eq(ResearchClaim::getPkId, pkId)
            .eq(ResearchClaim::getVerificationStatus, current.name())
            .eq(ResearchClaim::getVersion, claim.getVersion())
            .set(ResearchClaim::getVerificationStatus, target.name())
            .set(ResearchClaim::getVerificationMethod, ClaimVerificationMethod.HUMAN.name())
            .set(ResearchClaim::getVerifierId, verifierId)
            .set(ResearchClaim::getReviewReason, bo.getReason())
            .set(ResearchClaim::getUpdateBy, verifierId));
        if (updated != 1) throw new ServiceException("事实已被并发修改，请刷新重试", 409);
        com.quantpf.domain.entity.ResearchReview review = new com.quantpf.domain.entity.ResearchReview();
        review.setPkId(snowflake.nextId());
        review.setTargetType("CLAIM");
        review.setTargetId(pkId);
        review.setTargetVersion(claim.getVersion());
        review.setReviewAction(target == ClaimVerificationStatus.VERIFIED ? "CONFIRM" : "REJECT");
        review.setReason(JsonSafe.truncate(bo.getReason(), 1000));
        review.setRemark(current.name() + " -> " + target.name());
        review.setReviewerId(verifierId);
        review.setReviewedAt(java.time.LocalDateTime.now());
        review.setCreateBy(verifierId);
        reviewMapper.insert(review);
        log.info("事实主张人工核验完成：claimCode={}，{} → {}，verifierId={}",
            claim.getClaimCode(), current.name(), target.name(), verifierId);
        if (current == ClaimVerificationStatus.VERIFIED && target != ClaimVerificationStatus.VERIFIED
            || target == ClaimVerificationStatus.REVISED || target == ClaimVerificationStatus.INVALIDATED
            || target == ClaimVerificationStatus.EXPIRED || target == ClaimVerificationStatus.CONFLICTED) {
            // 已核验事实被修订 → 失效传播（thesis/prediction/card 标记复核，详设_2 §2.7-13）
            eventPublisher.publishEvent(new FactRevisedEvent(claim.getPkId(), claim.getClaimCode(), bo.getReason()));
            log.info("已发布事实修订事件：claimCode={}，target={}，reason={}", claim.getClaimCode(), target.name(), bo.getReason());
        }
    }

    /**
     * 分页查询事实主张（列表不带证据明细，防 N+1；详情单查）。
     *
     * @param verificationStatus 核验状态筛选（可空）
     * @param researchTaskId     任务筛选（可空）
     * @param pageQuery          分页参数
     */
    public PageResult<ResearchClaimVo> queryPage(String verificationStatus, Long researchTaskId, PageQuery pageQuery) {
        LambdaQueryWrapper<ResearchClaim> wrapper = new LambdaQueryWrapper<ResearchClaim>()
            .eq(StrUtil.isNotBlank(verificationStatus), ResearchClaim::getVerificationStatus, verificationStatus)
            .eq(researchTaskId != null, ResearchClaim::getResearchTaskId, researchTaskId)
            .orderByDesc(ResearchClaim::getCreateTime);
        Page<ResearchClaimVo> page = claimMapper.selectVoPage(pageQuery.build(), wrapper);
        List<ResearchClaimVo> rows = page.getRecords();
        if (rows != null) {
            rows.forEach(this::fillTexts);
        }
        return PageResult.build(rows, page.getTotal());
    }

    /**
     * 查询事实主张详情（含证据关联，一次聚合返回）。
     *
     * @param pkId 事实主张主键
     * @return 详情 Vo；不存在返回 null
     */
    public ResearchClaimVo queryDetail(Long pkId) {
        ResearchClaimVo vo = claimMapper.selectVoById(pkId);
        if (vo == null) {
            return null;
        }
        fillTexts(vo);
        List<ResearchEvidenceLinkVo> links = evidenceLinkMapper.selectVoList(
            new LambdaQueryWrapper<ResearchEvidenceLink>()
                .eq(ResearchEvidenceLink::getClaimId, pkId)
                .orderByAsc(ResearchEvidenceLink::getPkId));
        if (links != null) {
            links.forEach(link -> {
                link.setEvidenceTypeText(EvidenceSourceType.descOf(link.getEvidenceType()));
                link.setSupportLevelText(SupportLevel.descOf(link.getSupportLevel()));
            });
        }
        vo.setEvidenceLinks(links);
        return vo;
    }

    private ResearchClaim buildClaim(ResearchTask task, AiResearchDraft draft, Long thesisId,
                                     Map<String, Object> candidate, String statement, Long operator) {
        ResearchClaim claim = new ResearchClaim();
        claim.setPkId(snowflake.nextId());
        claim.setClaimCode("CL-" + snowflake.nextId());
        claim.setResearchTaskId(task.getPkId());
        claim.setDraftId(draft.getPkId());
        claim.setThesisId(thesisId);
        if (ClaimType.DATA_DERIVED.name().equalsIgnoreCase(StrUtil.nullToEmpty(JsonSafe.str(candidate, "claimType")))) {
            throw new ServiceException("AI 不能生成 DATA_DERIVED 主张，必须来自确定性计算服务");
        }
        claim.setClaimType(resolveClaimType(candidate));
        claim.setStatement(JsonSafe.truncate(statement.trim(), STATEMENT_MAX));
        claim.setSubjectType(JsonSafe.str(candidate, "subjectType"));
        claim.setSubjectRef(JsonSafe.toLong(firstNonNull(candidate.get("subjectRef"), candidate.get("subjectId"))));
        // 元数据由权威快照与治理记录填充，绝不采信 AI 的材料版本、时间、授权/质量/冲突字段。
        materialAuthority.populate(claim, materialAuthority.resolve(task, candidate));
        claim.setQuoteText(JsonSafe.str(firstNonNull(candidate.get("quoteText"), candidate.get("quote"))));
        claim.setQuoteLocation(JsonSafe.str(candidate, "quoteLocation"));
        claim.setStructuredFieldRef(JsonSafe.str(candidate, "structuredFieldRef"));
        // 事实生效期限不能由 AI 指定；人工核验/结构化推导另行提供依据。
        claim.setValidFrom(claim.getAvailableAt());
        claim.setValidTo(null);
        claim.setVerificationStatus(ClaimVerificationStatus.PENDING_VERIFICATION.name());
        // certainty 仅 AI 候选标记（EXPLICIT/INFERRED），非核验结论；缺省按推断处理
        claim.setCertainty(resolveCertainty(candidate));
        claim.setSnapshotId(task.getSnapshotId());
        claim.setVersion(1);
        claim.setCreateBy(operator);
        return claim;
    }

    private ResearchEvidenceLink buildEvidenceLink(ResearchClaim claim, Map<String, Object> candidate, Long operator) {
        String sourceRef = String.valueOf(claim.getMaterialId());
        if (claim.getMaterialId() == null && StrUtil.isBlank(sourceRef)) {
            // 无任何证据引用可挂载时不生成空关联
            return null;
        }
        ResearchEvidenceLink link = new ResearchEvidenceLink();
        link.setPkId(snowflake.nextId());
        link.setClaimId(claim.getPkId());
        link.setEvidenceType(EvidenceSourceType.AI_EXTRACTED.name());
        link.setMaterialId(claim.getMaterialId());
        link.setMaterialVersion(claim.getMaterialVersion());
        link.setSourceRef(JsonSafe.truncate(sourceRef, 255));
        link.setSupportLevel(SupportLevel.SUPPORTS.name());
        // AI 抽取的证据默认非独立来源（转载不算独立，详设2 §10.2 原则4）
        link.setIndependenceFlag(0);
        link.setCreateBy(operator);
        return link;
    }

    private String resolveClaimType(Map<String, Object> candidate) {
        String raw = JsonSafe.str(candidate, "claimType");
        if (raw != null) {
            for (ClaimType type : ClaimType.values()) {
                if (type.name().equalsIgnoreCase(raw)) {
                    return type.name();
                }
            }
            log.debug("事实候选 claimType [{}] 非法，按来源推断兜底", raw);
        }
        boolean hasMaterial = JsonSafe.toLong(firstNonNull(candidate.get("materialId"), candidate.get("materialRef"))) != null;
        return hasMaterial ? ClaimType.MEDIA_REPORT.name() : ClaimType.MODEL_INFERENCE.name();
    }

    private String resolveCertainty(Map<String, Object> candidate) {
        String raw = JsonSafe.str(candidate, "certainty");
        if (raw != null && ClaimCertainty.EXPLICIT.name().equalsIgnoreCase(raw)) {
            return ClaimCertainty.EXPLICIT.name();
        }
        return ClaimCertainty.INFERRED.name();
    }

    private ClaimVerificationStatus parseStatus(String raw) {
        if (StrUtil.isBlank(raw)) {
            throw new ServiceException("事实核验状态不能为空（QPF-RESEARCH-003）");
        }
        for (ClaimVerificationStatus status : ClaimVerificationStatus.values()) {
            if (status.name().equalsIgnoreCase(raw.trim())) {
                return status;
            }
        }
        throw new ServiceException(StrUtil.format("事实核验状态 [{}] 非法（QPF-RESEARCH-003）", raw));
    }

    private void fillTexts(ResearchClaimVo vo) {
        vo.setClaimTypeText(ClaimType.descOf(vo.getClaimType()));
        vo.setVerificationStatusText(ClaimVerificationStatus.descOf(vo.getVerificationStatus()));
        vo.setVerificationMethodText(ClaimVerificationMethod.descOf(vo.getVerificationMethod()));
        vo.setCertaintyText(ClaimCertainty.descOf(vo.getCertainty()));
    }

    private Object firstNonNull(Object a, Object b) {
        return a != null ? a : b;
    }
}

/*
 * 预留接口位（一期不实现，DATA_DERIVED 路径）：
 *
 * public interface IDataDerivedClaimService {
 *     // 从结构化数据确定性计算生成 claim（claim_type=DATA_DERIVED，
 *     // structured_field_ref 指向 quantpf_feature/data_point_in_time 字段，
 *     // verification_method=AUTO_RULE，不经 Dify/AI 链路）。
 *     List<Long> derive(String structuredFieldRef, Long instrumentId, java.time.LocalDateTime asOf);
 * }
 */
