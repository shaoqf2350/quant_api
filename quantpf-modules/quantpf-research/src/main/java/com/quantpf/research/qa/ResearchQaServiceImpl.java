package com.quantpf.research.qa;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.quantpf.common.dify.DifyAppService;
import com.quantpf.common.dify.DifyChatChunk;
import com.quantpf.common.dify.DifyRequest;
import com.quantpf.domain.bo.QaAskBo;
import com.quantpf.domain.entity.ResearchCard;
import com.quantpf.domain.entity.ResearchClaim;
import com.quantpf.domain.entity.ResearchNewsBrief;
import com.quantpf.domain.entity.ResearchQaLog;
import com.quantpf.domain.enums.BriefPublishStatus;
import com.quantpf.domain.enums.CardStatus;
import com.quantpf.domain.enums.CitationCheckStatus;
import com.quantpf.domain.enums.ClaimVerificationStatus;
import com.quantpf.domain.enums.QaIntentType;
import com.quantpf.domain.enums.ResearchDirection;
import com.quantpf.domain.persistence.mapper.ResearchCardMapper;
import com.quantpf.domain.persistence.mapper.ResearchClaimMapper;
import com.quantpf.domain.persistence.mapper.ResearchNewsBriefMapper;
import com.quantpf.domain.persistence.mapper.ResearchQaLogMapper;
import com.quantpf.domain.vo.ResearchQaLogVo;
import com.quantpf.research.config.ResearchProperties;
import com.quantpf.research.json.ResearchJson;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 研究问答服务实现（《详设_2 代码落地指导文档》§1.5-⑮ / §2.3 / §2.7 场景 21-22）。
 *
 * <p>编排：意图识别（关键词规则，QaIntentType 五类）→ 权限过滤结构化查询（仅
 * APPROVED 研究卡 top5 / 当日 PUBLISHED 速递 top5 / VERIFIED 事实主张，全部判空——
 * 无候选时上下文明确写"当前没有满足门禁的机会"，<strong>不虚构机会</strong>）→
 * 落 qa_log(PENDING) → DifyAppService.streamChat 流式回答（授权上下文经 inputs 传递）→
 * 流结束回调做引用一致性校验（答案中出现的 RC-/CL- 编码与 19 位速递编码必须全部落在
 * 授权引用集内，越界即 FAILED 降级"待补充"，场景 22）并回写 answer_final。</p>
 *
 * <p>流回调运行在 reactor 线程（无登录上下文）：userId/conversationId/授权引用集在
 * 调用线程捕获后随闭包传递；qa_log 更新为单语句小事务。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResearchQaServiceImpl implements IResearchQaService {

    /** 授权卡片/速递/主张上下文条数上限（详设文档 §2.7-21：top5） */
    private static final int CONTEXT_TOP_N = 5;
    /** 已核验主张上下文条数上限 */
    private static final int CLAIM_TOP_N = 10;
    /** 结论/主张文本截断长度（上下文瘦身，防 prompt 膨胀） */
    private static final int TEXT_LIMIT = 300;
    /** 答案中引用编码提取：研究卡 RC-雪花 / 主张 CL-雪花 */
    private static final Pattern CODE_REF = Pattern.compile("\\b(?:RC|CL)-\\d+\\b");
    /** 答案中引用编码提取：19 位速递编码（yyyyMMddHH+9位序号） */
    private static final Pattern NEWS_CODE_REF = Pattern.compile("\\b\\d{19}\\b");

    private final ResearchQaLogMapper qaLogMapper;
    private final ResearchCardMapper cardMapper;
    private final ResearchNewsBriefMapper briefMapper;
    private final ResearchClaimMapper claimMapper;
    private final ResearchProperties researchProperties;
    private final ObjectProvider<DifyAppService> difyAppServiceProvider;
    private final Snowflake snowflake;

    @Override
    public Flux<DifyChatChunk> ask(QaAskBo bo) {
        if (bo == null || StrUtil.isBlank(bo.getQuestion())) {
            throw new ServiceException("问题不能为空");
        }
        if (researchProperties.getQa() != null && !researchProperties.getQa().isEnabled()) {
            throw new ServiceException("研究问答功能未启用");
        }
        Long userId = AuditUsers.currentUserOrNull();
        if (userId == null) {
            throw new ServiceException("无法识别提问用户，请登录后重试");
        }
        DifyAppService difyAppService = difyAppServiceProvider.getIfAvailable();
        if (difyAppService == null) {
            throw new ServiceException("AI 对话服务不可用（quantpf.dify.enabled=false），请稍后重试");
        }

        String question = bo.getQuestion().trim();
        String conversationId = StrUtil.blankToDefault(bo.getConversationId(), IdUtil.fastSimpleUUID());
        // 1) 意图识别（关键词规则）
        QaIntentType intent = recognizeIntent(question);
        // 2) 权限过滤结构化查询组装授权上下文（无候选 → 明确"当前没有满足门禁的机会"）
        AuthorizedContext context = buildAuthorizedContext(intent);
        if (context.allowedRefs().isEmpty()) {
            return Flux.just(DifyChatChunk.answer("当前没有可用于回答的已核验研究证据；没有满足门禁的机会。请先准备授权材料并完成研究核验。"),
                DifyChatChunk.done(conversationId));
        }
        // 3) 落 qa_log(PENDING)（提问即留痕，回答回调再补 answer）
        Long logId = insertPendingLog(conversationId, question, intent, context, userId);

        // 4) Dify 流式组织回答（授权上下文经 inputs 传递，浏览器不触达 Dify 凭据）
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("conversationId", conversationId);
        inputs.put("intentType", intent == null ? null : intent.name());
        inputs.put("authorizedContext", context.contextText());
        inputs.put("asOfTime", LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        DifyRequest request = DifyRequest.ofChat(question, inputs);
        request.setConversationId(null); // 会话续聊以本服务 conversationId 为准，不复用 Dify 内部会话
        request.setUser(AuditUsers.currentUserIdMasked());

        StringBuilder answerBuffer = new StringBuilder();
        return difyAppService.streamChat(request)
            .collectList()
            .flatMapMany(chunks -> {
                for (DifyChatChunk chunk : chunks) {
                    if (DifyChatChunk.TYPE_ERROR.equals(chunk.type())) {
                        markAnswerFailed(logId, new IllegalStateException(chunk.content()), userId);
                        return Flux.just(DifyChatChunk.error("研究服务暂不可用，请稍后重试"), DifyChatChunk.done(conversationId));
                    }
                    if (DifyChatChunk.TYPE_ANSWER.equals(chunk.type()) && chunk.content() != null) {
                        answerBuffer.append(chunk.content());
                    }
                }
                String answer = answerBuffer.toString();
                Set<String> cited = extractCitedRefs(answer);
                boolean valid = !answer.isBlank() && !cited.isEmpty() && context.allowedRefs().containsAll(cited);
                String safe = valid ? answer : "现有证据不足或回答引用校验未通过，请补充材料或发起研究任务；当前没有经本问答批准的交易机会。";
                finalizeAnswer(logId, answer, context.allowedRefs(), userId);
                return Flux.just(DifyChatChunk.answer(safe), DifyChatChunk.done(conversationId));
            })
            .doOnError(error -> markAnswerFailed(logId, error, userId));
    }

    @Override
    public List<ResearchQaLogVo> history(String conversationId) {
        if (StrUtil.isBlank(conversationId)) {
            return List.of();
        }
        List<ResearchQaLogVo> rows = qaLogMapper.selectVoList(new LambdaQueryWrapper<ResearchQaLog>()
            .eq(ResearchQaLog::getConversationId, conversationId.trim())
            .eq(ResearchQaLog::getUserId, AuditUsers.currentUserOrNull())
            .orderByAsc(ResearchQaLog::getCreateTime)
            .orderByAsc(ResearchQaLog::getPkId));
        if (rows == null) {
            return List.of();
        }
        rows.forEach(vo -> {
            vo.setIntentTypeText(QaIntentType.descOf(vo.getIntentType()));
            vo.setCitationCheckStatusText(CitationCheckStatus.descOf(vo.getCitationCheckStatus()));
        });
        return rows;
    }

    /**
     * 意图识别（关键词规则，V5 §14.2 五类问答；无命中回落 DAILY_OPPORTUNITY 通用机会问询）。
     */
    private QaIntentType recognizeIntent(String question) {
        String q = question.toLowerCase();
        boolean stock = q.contains("股") || q.contains("个股") || q.contains("股票");
        boolean commodity = q.contains("商品") || q.contains("期货") || q.contains("现货");
        if (q.contains("概率") || q.contains("胜率")) {
            return QaIntentType.STOCK_PROBABILITY;
        }
        if (q.contains("质量") || q.contains("风险")) {
            return QaIntentType.STOCK_QUALITY;
        }
        if (commodity && (q.contains("多空") || q.contains("方向") || q.contains("看涨") || q.contains("看跌"))) {
            return QaIntentType.COMMODITY_DIRECTION;
        }
        if (commodity && (q.contains("新闻") || q.contains("消息") || q.contains("资讯"))) {
            return QaIntentType.COMMODITY_NEWS;
        }
        if (stock && (q.contains("新闻") || q.contains("消息") || q.contains("资讯"))) {
            return QaIntentType.COMMODITY_NEWS; // 个股新闻类同样走新闻上下文（五类之外的新闻问询归并）
        }
        // 场景 21："今天有没有建仓机会"类通用机会问询
        return QaIntentType.DAILY_OPPORTUNITY;
    }

    /**
     * 权限过滤结构化查询：APPROVED 卡片 top5 + 当日 PUBLISHED 速递 top5 + VERIFIED 主张；
     * 全部判空——无候选时上下文明确写"当前没有满足门禁的机会"（不虚构，场景 21）。
     */
    private AuthorizedContext buildAuthorizedContext(QaIntentType intent) {
        List<Map<String, Object>> cardRefs = new ArrayList<>();
        Set<String> allowed = new LinkedHashSet<>();
        StringBuilder text = new StringBuilder();

        List<ResearchCard> cards = cardMapper.selectList(new LambdaQueryWrapper<ResearchCard>()
            .eq(ResearchCard::getResearchStatus, CardStatus.APPROVED.name())
            .eq(ResearchCard::getCreateBy, AuditUsers.currentUserOrNull())
            .gt(ResearchCard::getValidUntil, LocalDateTime.now())
            .orderByDesc(ResearchCard::getCreateTime)
            .last("LIMIT " + CONTEXT_TOP_N));
        for (ResearchCard card : cards == null ? List.<ResearchCard>of() : cards) {
            Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("cardCode", card.getCardCode());
            ref.put("assetType", card.getAssetType());
            ref.put("direction", ResearchDirection.descOf(card.getDirection()));
            ref.put("researchPeriod", card.getResearchPeriod());
            ref.put("conclusion", JsonSafe.truncate(card.getResearchConclusion(), TEXT_LIMIT));
            cardRefs.add(ref);
            if (StrUtil.isNotBlank(card.getCardCode())) {
                allowed.add(card.getCardCode());
            }
            text.append("[研究卡 ").append(card.getCardCode()).append("] ")
                .append(StrUtil.nullToEmpty(card.getAssetType())).append(' ')
                .append(ResearchDirection.descOf(card.getDirection())).append(' ')
                .append(StrUtil.nullToEmpty(card.getResearchPeriod())).append('：')
                .append(StrUtil.maxLength(StrUtil.nullToEmpty(card.getResearchConclusion()), TEXT_LIMIT))
                .append('\n');
        }

        List<ResearchNewsBrief> briefs = briefMapper.selectList(new LambdaQueryWrapper<ResearchNewsBrief>()
            .eq(ResearchNewsBrief::getPublishStatus, BriefPublishStatus.PUBLISHED.name())
            .orderByDesc(ResearchNewsBrief::getBriefDate)
            .orderByDesc(ResearchNewsBrief::getPkId)
            .last("LIMIT " + CONTEXT_TOP_N));
        List<Map<String, Object>> briefRefs = new ArrayList<>();
        LocalDate today = LocalDate.now();
        for (ResearchNewsBrief brief : briefs == null ? List.<ResearchNewsBrief>of() : briefs) {
            // 当日 PUBLISHED 速递 top5（非当日的不进入上下文）
            if (brief.getBriefDate() == null || !today.equals(brief.getBriefDate())) {
                continue;
            }
            Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("newsCode", brief.getNewsCode());
            ref.put("category", brief.getCategory());
            ref.put("title", brief.getTitle());
            briefRefs.add(ref);
            if (StrUtil.isNotBlank(brief.getNewsCode())) {
                allowed.add(brief.getNewsCode());
            }
            text.append("[速递 ").append(brief.getNewsCode()).append("] ")
                .append(StrUtil.nullToEmpty(brief.getCategory())).append('：')
                .append(StrUtil.nullToEmpty(brief.getTitle())).append('\n');
        }

        List<ResearchClaim> claims = claimMapper.selectList(new LambdaQueryWrapper<ResearchClaim>()
            .eq(ResearchClaim::getVerificationStatus, ClaimVerificationStatus.VERIFIED.name())
            .eq(ResearchClaim::getCreateBy, AuditUsers.currentUserOrNull())
            .in(ResearchClaim::getAuthorizationStatus, "CONFIRMED", "PERSONAL_RESEARCH_ALLOWED")
            .le(ResearchClaim::getAvailableAt, LocalDateTime.now())
            .orderByDesc(ResearchClaim::getCreateTime)
            .last("LIMIT " + CLAIM_TOP_N));
        List<Map<String, Object>> claimRefs = new ArrayList<>();
        for (ResearchClaim claim : claims == null ? List.<ResearchClaim>of() : claims) {
            Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("claimCode", claim.getClaimCode());
            ref.put("statement", JsonSafe.truncate(claim.getStatement(), TEXT_LIMIT));
            claimRefs.add(ref);
            if (StrUtil.isNotBlank(claim.getClaimCode())) {
                allowed.add(claim.getClaimCode());
            }
            text.append("[已核验事实 ").append(claim.getClaimCode()).append("] ")
                .append(StrUtil.maxLength(StrUtil.nullToEmpty(claim.getStatement()), TEXT_LIMIT))
                .append('\n');
        }

        if (cardRefs.isEmpty()) {
            // 场景 21 铁律：无候选过门禁 → 明确说明，不得虚构机会
            text.insert(0, "【授权结论】当前没有满足门禁的机会：暂无 APPROVED 研究卡。\n");
        }
        Map<String, Object> queryRefs = new LinkedHashMap<>();
        queryRefs.put("intentType", intent == null ? null : intent.name());
        queryRefs.put("approvedCards", cardRefs);
        queryRefs.put("publishedBriefsToday", briefRefs);
        queryRefs.put("verifiedClaims", claimRefs);
        return new AuthorizedContext(text.toString(), allowed, ResearchJson.toJson(queryRefs));
    }

    /**
     * 提问即落 qa_log（PENDING）；query_refs 记录 Spring Boot 实际执行的结构化查询与结果引用。
     */
    private Long insertPendingLog(String conversationId, String question, QaIntentType intent,
                                  AuthorizedContext context, Long userId) {
        ResearchQaLog qaLog = new ResearchQaLog();
        qaLog.setPkId(snowflake.nextId());
        qaLog.setConversationId(conversationId);
        qaLog.setQuestion(question);
        qaLog.setIntentType(intent == null ? null : intent.name());
        qaLog.setQueryRefs(context.queryRefsJson());
        qaLog.setCitationCheckStatus(CitationCheckStatus.PENDING.name());
        qaLog.setUserId(userId);
        qaLog.setCreateBy(userId);
        qaLogMapper.insert(qaLog);
        log.info("研究问答已受理：qaLogId={}，conversationId={}，intent={}，授权引用数={}",
            qaLog.getPkId(), conversationId, intent, context.allowedRefs().size());
        return qaLog.getPkId();
    }

    /**
     * 流结束回调：引用一致性校验（场景 22）→ 回写 answer_draft/answer_final/citation_check_status。
     *
     * <p>校验规则（确定性代码）：答案文本中出现的 RC-/CL- 编码与 19 位速递编码必须全部
     * 落在授权引用集内；出现越界编码 → FAILED，answer_final 置"待补充"降级文案
     * （草稿原文仍保留 answer_draft 供审计）。</p>
     */
    private void finalizeAnswer(Long logId, String answer, Set<String> allowedRefs, Long userId) {
        try {
            String draft = StrUtil.nullToEmpty(answer);
            Set<String> cited = extractCitedRefs(draft);
            Set<String> outOfScope = new LinkedHashSet<>(cited);
            outOfScope.removeAll(allowedRefs);
            boolean passed = !draft.isBlank() && !cited.isEmpty() && outOfScope.isEmpty();
            String finalAnswer = passed ? draft : "该回答引用超出授权查询结果，内容待补充（请发起研究任务核实）。";
            qaLogMapper.update(null, new LambdaUpdateWrapper<ResearchQaLog>()
                .eq(ResearchQaLog::getPkId, logId)
                .set(ResearchQaLog::getAnswerDraft, draft)
                .set(ResearchQaLog::getAnswerFinal, passed ? draft : finalAnswer)
                .set(ResearchQaLog::getCitationCheckStatus,
                    passed ? CitationCheckStatus.PASSED.name() : CitationCheckStatus.FAILED.name())
                .set(ResearchQaLog::getAnsweredAt, LocalDateTime.now())
                .set(ResearchQaLog::getRemark, passed ? null
                    : JsonSafe.truncate("引用越界：" + String.join(",", outOfScope), 480))
                .set(ResearchQaLog::getUpdateBy, userId));
            if (!passed) {
                log.warn("问答引用校验 FAILED（场景 22），答案降级待补充：qaLogId={}，越界引用={}", logId, outOfScope);
            } else {
                log.info("问答回答完成：qaLogId={}，answerLen={}，citedRefs={}", logId, draft.length(), cited.size());
            }
        } catch (Exception e) {
            log.error("问答回答回写失败（不影响已推送的 SSE 内容）：qaLogId={}", logId, e);
        }
    }

    /**
     * 流异常回调：citation_check_status 保持 PENDING，错误信息留痕 remark（答案未完成不作 FAILED 判定）。
     */
    private void markAnswerFailed(Long logId, Throwable error, Long userId) {
        try {
            qaLogMapper.update(null, new LambdaUpdateWrapper<ResearchQaLog>()
                .eq(ResearchQaLog::getPkId, logId)
                .set(ResearchQaLog::getRemark,
                    JsonSafe.truncate("回答流异常：" + StrUtil.nullToEmpty(error.getMessage()), 480))
                .set(ResearchQaLog::getUpdateBy, userId));
        } catch (Exception e) {
            log.error("问答异常留痕失败：qaLogId={}", logId, e);
        }
    }

    /**
     * 提取答案中引用的编码（RC-/CL-/19位速递编码；去重保序）。
     */
    private Set<String> extractCitedRefs(String answer) {
        Set<String> refs = new LinkedHashSet<>();
        if (StrUtil.isBlank(answer)) {
            return refs;
        }
        Matcher codeMatcher = CODE_REF.matcher(answer);
        while (codeMatcher.find()) {
            refs.add(codeMatcher.group());
        }
        Matcher newsMatcher = NEWS_CODE_REF.matcher(answer);
        while (newsMatcher.find()) {
            refs.add(newsMatcher.group());
        }
        return refs;
    }

    /**
     * 授权上下文快照（调用线程构建，流回调只读）。
     *
     * @param contextText   传给 Dify 的授权上下文文本
     * @param allowedRefs   授权引用编码集（引用一致性校验白名单）
     * @param queryRefsJson 实际执行的结构化查询与结果引用（qa_log.query_refs）
     */
    private record AuthorizedContext(String contextText, Set<String> allowedRefs, String queryRefsJson) {
    }
}
