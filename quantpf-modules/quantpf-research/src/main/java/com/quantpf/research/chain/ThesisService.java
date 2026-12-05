package com.quantpf.research.chain;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.quantpf.domain.entity.AiResearchDraft;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.entity.ResearchThesis;
import com.quantpf.domain.enums.ThesisStatus;
import com.quantpf.domain.persistence.mapper.ResearchThesisMapper;
import com.quantpf.domain.vo.ResearchThesisVo;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 研究解释/假设服务（《详设_2 代码落地指导文档》§1.5-⑦、详设2 §12.1，研究链解释层）。
 *
 * <p>从校验通过草稿的 impactVariables / transmissionChain 生成 ResearchThesis（状态 DRAFT）；
 * 传导链中的<strong>数值全部来自 Spring Boot 确定性计算，AI 只组织逻辑与语言</strong>——
 * 本服务原样保存 AI 草稿文本，不做数值加工；数值化在筛选/卡片链（模块二 C2）完成。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ThesisService {

    /** 空 JSON 数组占位（impact_variables/transmission_chain 列 NOT NULL） */
    private static final String EMPTY_JSON_ARRAY = "[]";

    private final ResearchThesisMapper thesisMapper;
    private final Snowflake snowflake;
    private final com.quantpf.domain.persistence.mapper.ResearchClaimMapper claimMapper;
    private final com.quantpf.domain.persistence.mapper.ResearchCounterEvidenceMapper counterMapper;
    private final com.quantpf.domain.persistence.mapper.ResearchReviewMapper reviewMapper;
    private final com.quantpf.research.fact.FactMaterialAuthority materialAuthority;

    /**
     * 从校验通过的草稿生成解释（DRAFT）。
     *
     * @param task    研究任务（非空）
     * @param draft   AI 草稿（非空）
     * @param outputs 解析后的 Dify outputs（impactVariables/transmissionChain 等的权威来源）
     * @return 解释主键；草稿无解释主体（影响变量与传导链均缺失）时返回 null（不硬造解释）
     */
    @Transactional(rollbackFor = Exception.class)
    public Long createFromDraft(ResearchTask task, AiResearchDraft draft, Map<String, Object> outputs) {
        String impactVariables = JsonSafe.toJson(outputs == null ? null : outputs.get("impactVariables"));
        String transmissionChain = JsonSafe.toJson(outputs == null ? null : outputs.get("transmissionChain"));
        if (StrUtil.isBlank(impactVariables) && StrUtil.isBlank(transmissionChain)) {
            log.info("草稿无影响变量/传导链主体，跳过解释生成，taskId={}，draftId={}", task.getPkId(), draft.getPkId());
            return null;
        }
        ResearchThesis thesis = new ResearchThesis();
        thesis.setPkId(snowflake.nextId());
        thesis.setThesisCode("TH-" + snowflake.nextId());
        thesis.setResearchTaskId(task.getPkId());
        thesis.setDraftId(draft.getPkId());
        thesis.setImpactVariables(StrUtil.blankToDefault(impactVariables, EMPTY_JSON_ARRAY));
        thesis.setTransmissionChain(StrUtil.blankToDefault(transmissionChain, EMPTY_JSON_ARRAY));
        thesis.setDirectBeneficiaries(JsonSafe.toJson(outputs == null ? null : outputs.get("directBeneficiaries")));
        thesis.setPotentialLosers(JsonSafe.toJson(outputs == null ? null : outputs.get("potentialLosers")));
        thesis.setReverseTransmission(JsonSafe.toJson(outputs == null ? null : outputs.get("reverseTransmission")));
        thesis.setUnknownItems(JsonSafe.toJson(outputs == null ? null : outputs.get("unknownItems")));
        thesis.setFollowUpDataRequired(StrUtil.blankToDefault(
            JsonSafe.toJson(outputs == null ? null : outputs.get("followUpDataRequired")),
            draft == null ? null : draft.getFollowUpDataRequired()));
        thesis.setStatus(ThesisStatus.DRAFT.name());
        thesis.setVersion(1);
        if (task.getAsOfTime() == null) throw new ServiceException("解释缺少任务研究时点，不能伪造当前时点");
        thesis.setAsOfTime(task.getAsOfTime());
        thesis.setCreateBy(AuditUsers.currentUserOrNull());
        thesisMapper.insert(thesis);
        log.info("研究解释已生成（DRAFT）：thesisCode={}，taskId={}，draftId={}",
            thesis.getThesisCode(), task.getPkId(), draft.getPkId());
        return thesis.getPkId();
    }

    /**
     * 激活解释（DRAFT → ACTIVE；人工确认或下游链推进时调用）。
     *
     * @param thesisId 解释主键
     */
    @Transactional(rollbackFor = Exception.class)
    public void activate(Long thesisId, Integer targetVersion, String reason) {
        cn.dev33.satoken.stp.StpUtil.checkPermission("quant:research:claim:verify");
        Long reviewer = AuditUsers.currentUserOrNull();
        if (reviewer == null || StrUtil.isBlank(reason)) throw new ServiceException("解释审核需登录并填写理由");
        ResearchThesis thesis = thesisMapper.selectOne(new LambdaQueryWrapper<ResearchThesis>()
            .eq(ResearchThesis::getPkId, thesisId).last("FOR UPDATE"));
        if (thesis == null) throw new ServiceException("研究解释不存在（QPF-RESEARCH-011）");
        if (targetVersion == null || !targetVersion.equals(thesis.getVersion())) {
            throw new ServiceException("解释审核版本冲突，请刷新重试", 409);
        }
        if (!ThesisStatus.DRAFT.name().equals(thesis.getStatus())) {
            throw new ServiceException("仅草稿解释可审核生效，失效/待重算解释必须生成新内容版本");
        }
        List<com.quantpf.domain.entity.ResearchClaim> claims = claimMapper.selectList(
            new LambdaQueryWrapper<com.quantpf.domain.entity.ResearchClaim>()
                .eq(com.quantpf.domain.entity.ResearchClaim::getThesisId, thesisId).last("FOR UPDATE"));
        if (claims == null || claims.isEmpty()) throw new ServiceException("解释缺少事实依据，不能生效");
        for (var claim : claims) {
            if (!"VERIFIED".equals(claim.getVerificationStatus())) throw new ServiceException("解释关联事实尚未全部核验");
            materialAuthority.assertVerifiedMetadata(claim, thesis.getAsOfTime());
        }
        List<com.quantpf.domain.entity.ResearchCounterEvidence> counters = counterMapper.selectList(
            new LambdaQueryWrapper<com.quantpf.domain.entity.ResearchCounterEvidence>()
                .eq(com.quantpf.domain.entity.ResearchCounterEvidence::getThesisId, thesisId).last("FOR UPDATE"));
        if (counters == null || counters.isEmpty() || counters.stream().anyMatch(c -> !"CHECKED".equals(c.getResponseStatus()))) {
            throw new ServiceException("反方研究缺失、未核查、无法核查或反方成立，不能生效");
        }
        int changed = thesisMapper.update(null, new LambdaUpdateWrapper<ResearchThesis>()
            .eq(ResearchThesis::getPkId, thesisId).eq(ResearchThesis::getVersion, targetVersion)
            .eq(ResearchThesis::getStatus, ThesisStatus.DRAFT.name())
            .set(ResearchThesis::getStatus, ThesisStatus.ACTIVE.name())
            .set(ResearchThesis::getUpdateBy, reviewer));
        if (changed != 1) throw new ServiceException("解释状态被并发修改，请刷新重试", 409);
        var review = new com.quantpf.domain.entity.ResearchReview();
        review.setPkId(snowflake.nextId());
        review.setTargetType("THESIS");
        review.setTargetId(thesisId);
        review.setTargetVersion(targetVersion);
        review.setReviewAction("CONFIRM");
        review.setReason(JsonSafe.truncate(reason, 1000));
        review.setReviewerId(reviewer);
        review.setReviewedAt(LocalDateTime.now());
        review.setCreateBy(reviewer);
        reviewMapper.insert(review);
    }

    /**
     * 分页查询解释。
     *
     * @param status         状态筛选（可空）
     * @param researchTaskId 任务筛选（可空）
     * @param pageQuery      分页参数
     */
    public PageResult<ResearchThesisVo> queryPage(String status, Long researchTaskId, PageQuery pageQuery) {
        LambdaQueryWrapper<ResearchThesis> wrapper = new LambdaQueryWrapper<ResearchThesis>()
            .eq(StrUtil.isNotBlank(status), ResearchThesis::getStatus, status)
            .eq(researchTaskId != null, ResearchThesis::getResearchTaskId, researchTaskId)
            .orderByDesc(ResearchThesis::getCreateTime);
        Page<ResearchThesisVo> page = thesisMapper.selectVoPage(pageQuery.build(), wrapper);
        List<ResearchThesisVo> rows = page.getRecords();
        if (rows != null) {
            rows.forEach(vo -> vo.setStatusText(ThesisStatus.descOf(vo.getStatus())));
        }
        return PageResult.build(rows, page.getTotal());
    }
}
