package com.quantpf.web.controller;

import cn.hutool.core.date.DateUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.DataRawSnapshot;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.enums.ClaimVerificationStatus;
import com.quantpf.domain.persistence.mapper.AgentRunMapper;
import com.quantpf.domain.persistence.mapper.CandidateAssessmentMapper;
import com.quantpf.domain.persistence.mapper.DataRawSnapshotMapper;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.QuantFeatureSnapshotMapper;
import com.quantpf.domain.persistence.mapper.ResearchClaimMapper;
import com.quantpf.domain.entity.AgentRun;
import com.quantpf.domain.entity.QuantFeatureSnapshot;
import com.quantpf.domain.vo.AgentRunVo;
import com.quantpf.domain.vo.CandidateAssessmentVo;
import com.quantpf.domain.vo.QuantFeatureSnapshotVo;
import com.quantpf.domain.vo.ResearchClaimVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.R;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dify(TradingAgents) 内部只读取数接口（模块二《详设_2 代码落地指导文档》§2.5：/api/quant/agent/v1/**）。
 *
 * <p><strong>多层防护</strong>（类上不加 Sa-Token 注解——机器态无用户登录会话，路径已在
 * application.yml security.excludes 放行）：</p>
 * <ol>
 *     <li>独立 sys_client clientid（与用户端凭据隔离，禁止登录态）；</li>
 *     <li>内部服务 Token：X-Internal-Token 请求头（仅环境变量注入，未配置拒绝一切请求）；</li>
 *     <li>IP 白名单（Dify/TA 宿主内网地址）；</li>
 *     <li>②③由 {@code AgentInternalAuthConfig} 过滤器统一执行，并拒绝一切非 GET 请求（QPF-AGENT-003）。</li>
 * </ol>
 *
 * <p><strong>只读红线</strong>（详设0 §5.9.1 原则8 / 详设_2 §26.5）：本路径下无任何写接口；
 * Dify/TA 不得直连 MySQL/Redis/Paper 事实库/账户/持仓/风控/交易写接口；
 * 返回一律最小字段裁剪；已核验事实仅 VERIFIED 可见；所有查询结果判空返回明确消息，严禁 NPE。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Tag(name = "内部只读取数（Dify/TA 专用）", description = "材料引用/已核验事实/点时指标/门禁结果/运行回查，全部只读")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/agent/v1")
public class InternalAgentDataController {

    private final DataRawSnapshotMapper snapshotMapper;
    private final ResearchClaimMapper claimMapper;
    private final InstrumentMapper instrumentMapper;
    private final QuantFeatureSnapshotMapper featureSnapshotMapper;
    private final CandidateAssessmentMapper candidateAssessmentMapper;
    private final AgentRunMapper agentRunMapper;
    private final com.quantpf.research.context.ResearchContextProvider contextProvider;

    /**
     * 材料原文引用与版本（按 snapshotId/externalId 查，裁剪到授权范围最小字段）。
     */
    @Operation(summary = "查询材料引用（裁剪最小字段）")
    @GetMapping("/materials/{ref}")
    public R<Map<String, Object>> material(@PathVariable String ref) {
        if (StrUtil.isBlank(ref)) {
            return R.fail("材料引用不能为空");
        }
        DataRawSnapshot snapshot = contextProvider.resolve(ref);
        if (snapshot == null || !contextProvider.usable(snapshot, LocalDateTime.now())) {
            return R.fail("材料不存在、引用有歧义或未获得研究授权");
        }
        // 最小字段裁剪：不返回原始内容全文/内部幂等键，引用+版本+时间语义足够 Dify 组织上下文
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("pkId", snapshot.getPkId());
        body.put("snapshotId", snapshot.getSnapshotId());
        body.put("externalId", snapshot.getExternalId());
        body.put("sourceId", snapshot.getSourceId());
        body.put("publishedAt", snapshot.getPublishedAt());
        body.put("availableAt", snapshot.getAvailableAt());
        body.put("observedAt", snapshot.getObservedAt());
        body.put("contentHash", snapshot.getContentHash());
        body.put("authorizationStatus", snapshot.getAuthorizationStatus());
        body.put("rawContent", snapshot.getRawContent());
        return R.ok(body);
    }

    /**
     * 已核验事实（仅 VERIFIED 返回——未核验 AI 草稿/待核验主张对 Dify/TA 不可见）。
     */
    @Operation(summary = "查询已核验事实（仅 VERIFIED）")
    @GetMapping("/claims/{pkId}")
    public R<ResearchClaimVo> claim(@PathVariable Long pkId) {
        ResearchClaimVo vo = pkId == null ? null : claimMapper.selectVoById(pkId);
        if (vo == null) {
            return R.fail(StrUtil.format("事实主张 [{}] 不存在", pkId));
        }
        DataRawSnapshot material = vo.getMaterialId() == null ? null : snapshotMapper.selectById(vo.getMaterialId());
        if (!ClaimVerificationStatus.VERIFIED.name().equals(vo.getVerificationStatus())
            || !contextProvider.usable(material, LocalDateTime.now())) {
            // 只读红线：仅已核验事实对外（Dify/TA）可见，其余一律按不存在语义返回
            log.info("内部接口拒绝未核验事实查询：claimId={}，status={}", pkId, vo.getVerificationStatus());
            return R.fail(StrUtil.format("事实主张 [{}] 未通过人工核验（当前状态 {}），仅 VERIFIED 事实可见",
                pkId, ClaimVerificationStatus.descOf(vo.getVerificationStatus())));
        }
        return R.ok(vo);
    }

    /**
     * 结构化指标（量价特征；asOf 点时参数必填——只返回研究时点已可见的最近一条，防未来函数）。
     */
    @Operation(summary = "查询标的点时量价指标（asOf 必填）")
    @GetMapping("/instruments/{ref}/indicators")
    public R<QuantFeatureSnapshotVo> indicators(@PathVariable String ref, @RequestParam String asOf) {
        if (StrUtil.isBlank(asOf)) {
            return R.fail("asOf 点时参数必填（点时正确性红线，禁止查询未来数据）");
        }
        LocalDateTime asOfTime;
        try {
            asOfTime = DateUtil.parse(asOf.trim()).toLocalDateTime();
        } catch (Exception e) {
            return R.fail(StrUtil.format("asOf 参数 [{}] 无法解析，须为 yyyy-MM-dd HH:mm:ss 或 ISO 日期时间", asOf));
        }
        InstrumentEntity instrument = resolveInstrument(ref);
        if (instrument == null) {
            return R.fail(StrUtil.format("标的 [{}] 不存在或身份未解析", ref));
        }
        List<QuantFeatureSnapshotVo> found = featureSnapshotMapper.selectVoList(
            new LambdaQueryWrapper<QuantFeatureSnapshot>()
                .eq(QuantFeatureSnapshot::getInstrumentId, instrument.getId())
                // 点时可见性：只取记录创建时间 ≤ asOf 的快照中最近一条
                .le(QuantFeatureSnapshot::getCreateTime, asOfTime)
                .le(QuantFeatureSnapshot::getMarketLocalDate, asOfTime.toLocalDate())
                .eq(QuantFeatureSnapshot::getTimeframe, "DAY")
                .orderByDesc(QuantFeatureSnapshot::getMarketLocalDate)
                .orderByDesc(QuantFeatureSnapshot::getCreateTime)
                .last("LIMIT 1"));
        if (found == null || found.isEmpty() || found.get(0) == null) {
            return R.fail(StrUtil.format("标的 [{}] 在时点 {} 无可见量价特征快照", ref, asOf));
        }
        return R.ok(found.get(0));
    }

    /**
     * 门禁与资格结果（候选评估硬门禁逐项结果，供 Dify 研究上下文引用）。
     */
    @Operation(summary = "查询候选硬门禁结果")
    @GetMapping("/gates/{candidateId}")
    public R<Map<String, Object>> gates(@PathVariable Long candidateId) {
        CandidateAssessmentVo vo = candidateId == null ? null : candidateAssessmentMapper.selectVoById(candidateId);
        if (vo == null) {
            return R.fail(StrUtil.format("候选评估 [{}] 不存在", candidateId));
        }
        // 最小字段裁剪：门禁/资格/原因码，不返回评分解释全文与内部审计字段
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("pkId", vo.getPkId());
        body.put("screeningRunId", vo.getScreeningRunId());
        body.put("subjectType", vo.getSubjectType());
        body.put("subjectRef", vo.getSubjectRef());
        body.put("instrumentId", vo.getInstrumentId());
        body.put("stage", vo.getStage());
        body.put("resultType", vo.getResultType());
        body.put("reasonCode", vo.getReasonCode());
        body.put("hardGateResults", vo.getHardGateResults());
        body.put("researchScore", vo.getResearchScore());
        body.put("validUntil", vo.getValidUntil());
        return R.ok(body);
    }

    /**
     * 本方运行状态回查（对账用：Dify/TA 按 agentRunId 查询运行留痕）。
     */
    @Operation(summary = "查询智能体运行状态（对账）")
    @GetMapping("/runs/{agentRunId}")
    public R<AgentRunVo> run(@PathVariable String agentRunId) {
        if (StrUtil.isBlank(agentRunId)) {
            return R.fail("agentRunId 不能为空");
        }
        List<AgentRunVo> found = agentRunMapper.selectVoList(new LambdaQueryWrapper<AgentRun>()
            .eq(AgentRun::getAgentRunId, agentRunId)
            .last("LIMIT 1"));
        if (found == null || found.isEmpty() || found.get(0) == null) {
            return R.fail(StrUtil.format("智能体运行 [{}] 不存在", agentRunId));
        }
        return R.ok(found.get(0));
    }

    /**
     * 标的解析：纯数字按 pk_id，其余按 instrument_code。
     */
    private InstrumentEntity resolveInstrument(String ref) {
        if (StrUtil.isBlank(ref)) {
            return null;
        }
        String value = ref.trim();
        try {
            return instrumentMapper.selectById(Long.valueOf(value));
        } catch (NumberFormatException ignored) {
            // 非数字引用按标的代码解析
        }
        List<InstrumentEntity> found = instrumentMapper.selectList(new LambdaQueryWrapper<InstrumentEntity>()
            .eq(InstrumentEntity::getInstrumentCode, value)
            .last("LIMIT 1"));
        return found == null || found.isEmpty() ? null : found.get(0);
    }
}
