package com.quantpf.research.chain;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.AgentDebateMessage;
import com.quantpf.domain.entity.AiResearchDraft;
import com.quantpf.domain.entity.ResearchCounterEvidence;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.enums.AgentRoleCode;
import com.quantpf.domain.enums.CounterEvidenceType;
import com.quantpf.domain.enums.CounterResponseStatus;
import com.quantpf.domain.persistence.mapper.AgentDebateMessageMapper;
import com.quantpf.domain.persistence.mapper.ResearchCounterEvidenceMapper;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 反方研究服务（《详设_2 代码落地指导文档》§1.5-⑨、详设2 §12.3）。
 *
 * <p>反方证据双来源：① 草稿 counterQuestions（Dify 输出的反方问题/证伪条件）；
 * ② 多智能体辩论中 BEAR / RISK_* 角色的发言（保留分歧，不抹平——详设0 §5.9.1）。
 * 生成记录 response_status=UNCHECKED，等待人工核查；thesis/claim/card 至少挂一处（应用层校验）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CounterEvidenceService {

    /** content 列长度（VARCHAR(2000)，落库截断） */
    private static final int CONTENT_MAX = 2000;

    /** 反方角色（辩论消息中提取反方观点的来源角色） */
    private static final List<String> COUNTER_ROLES = List.of(
        AgentRoleCode.BEAR.name(),
        AgentRoleCode.RISK_CONSERVATIVE.name(),
        AgentRoleCode.RISK_NEUTRAL.name(),
        AgentRoleCode.RISK_AGGRESSIVE.name());

    private final ResearchCounterEvidenceMapper counterEvidenceMapper;
    private final AgentDebateMessageMapper debateMessageMapper;
    private final Snowflake snowflake;
    private final InvalidationPropagationService invalidationService;

    public org.dromara.common.core.domain.PageResult<com.quantpf.domain.vo.ResearchCounterEvidenceVo> queryPage(
            Long thesisId, String responseStatus, org.dromara.common.mybatis.core.page.PageQuery pageQuery) {
        var page = counterEvidenceMapper.selectVoPage(pageQuery.build(), new LambdaQueryWrapper<ResearchCounterEvidence>()
            .eq(thesisId != null, ResearchCounterEvidence::getThesisId, thesisId)
            .eq(StrUtil.isNotBlank(responseStatus), ResearchCounterEvidence::getResponseStatus, responseStatus)
            .orderByDesc(ResearchCounterEvidence::getPkId));
        page.getRecords().forEach(vo -> {
            vo.setCounterTypeText(CounterEvidenceType.descOf(vo.getCounterType()));
            vo.setResponseStatusText(CounterResponseStatus.descOf(vo.getResponseStatus()));
        });
        return org.dromara.common.core.domain.PageResult.build(page.getRecords(), page.getTotal());
    }

    /** 反方响应只允许从 UNCHECKED 一次性推进，响应不可覆盖；复研生成新记录以保留历史。 */
    @Transactional(rollbackFor = Exception.class)
    public void respond(Long id, String expectedStatus, String targetStatus, String reason) {
        cn.dev33.satoken.stp.StpUtil.checkPermission("quant:research:claim:verify");
        Long reviewer = AuditUsers.currentUserOrNull();
        if (reviewer == null || StrUtil.isBlank(reason)) throw new org.dromara.common.core.exception.ServiceException("反方响应需登录并填写依据");
        CounterResponseStatus target;
        try {
            target = CounterResponseStatus.valueOf(StrUtil.nullToEmpty(targetStatus).trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new org.dromara.common.core.exception.ServiceException("反方响应状态非法");
        }
        if (target == CounterResponseStatus.UNCHECKED || !CounterResponseStatus.UNCHECKED.name().equals(expectedStatus)) {
            throw new org.dromara.common.core.exception.ServiceException("反方只允许从未核查推进至明确响应状态");
        }
        ResearchCounterEvidence counter = counterEvidenceMapper.selectOne(new LambdaQueryWrapper<ResearchCounterEvidence>()
            .eq(ResearchCounterEvidence::getPkId, id).last("FOR UPDATE"));
        if (counter == null || !expectedStatus.equals(counter.getResponseStatus())) {
            throw new org.dromara.common.core.exception.ServiceException("反方记录已被处理，请刷新重试", 409);
        }
        int changed = counterEvidenceMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ResearchCounterEvidence>()
            .eq(ResearchCounterEvidence::getPkId, id).eq(ResearchCounterEvidence::getResponseStatus, expectedStatus)
            .set(ResearchCounterEvidence::getResponseStatus, target.name())
            .set(ResearchCounterEvidence::getRespondedBy, reviewer)
            .set(ResearchCounterEvidence::getRespondedAt, java.time.LocalDateTime.now())
            .set(ResearchCounterEvidence::getResponseNote, JsonSafe.truncate(reason, 500))
            .set(ResearchCounterEvidence::getUpdateBy, reviewer));
        if (changed != 1) throw new org.dromara.common.core.exception.ServiceException("反方响应并发冲突", 409);
        // 反方表无 version 列；expectedStatus CAS + 一次性响应及 responded_by/at/note 保留完整处理历史。
        if (target != CounterResponseStatus.CHECKED) {
            invalidationService.invalidateCounter(counter, "反方响应 " + target.name() + "：" + reason);
        }
    }

    /**
     * 从草稿反方问题 + 辩论反方角色发言生成反方研究记录。
     *
     * @param task       研究任务（非空）
     * @param draft      AI 草稿（counterQuestions 来源，可空）
     * @param thesisId   归属解释ID（可空；thesis/claim/card 全空时拒绝生成并告警）
     * @param outputs    解析后的 Dify outputs（counterQuestions 权威来源，可空）
     * @param agentRunPk 关联辩论运行主键（可空）
     * @return 生成的反方记录主键列表（无来源时为空列表）
     */
    @Transactional(rollbackFor = Exception.class)
    public List<Long> createFromDraft(ResearchTask task, AiResearchDraft draft, Long thesisId,
                                      Map<String, Object> outputs, Long agentRunPk) {
        if (thesisId == null) {
            // 应用层校验：thesis/claim/card 至少挂一处；本路径只有 thesis 可挂，缺失则不生成
            log.warn("无归属解释（thesis/claim/card 至少挂一处），跳过反方研究生成，taskId={}", task.getPkId());
            return List.of();
        }
        Long operator = AuditUsers.currentUserOrNull();
        List<ResearchCounterEvidence> records = new ArrayList<>();
        // 1) 草稿反方问题（优先 outputs，草稿列兜底）
        List<Map<String, Object>> questions = JsonSafe.listOfMaps(outputs == null ? null : outputs.get("counterQuestions"));
        if (questions.isEmpty() && draft != null) {
            questions = JsonSafe.listOfMaps(draft.getCounterQuestions());
        }
        for (Map<String, Object> question : questions) {
            ResearchCounterEvidence record = buildFromQuestion(task, thesisId, question, operator);
            if (record != null) {
                records.add(record);
            }
        }
        // 2) 辩论反方角色发言（BEAR/RISK_*，原文保真截断）
        if (agentRunPk != null) {
            List<AgentDebateMessage> messages = debateMessageMapper.selectList(
                new LambdaQueryWrapper<AgentDebateMessage>()
                    .eq(AgentDebateMessage::getAgentRunPk, agentRunPk)
                    .in(AgentDebateMessage::getRoleCode, COUNTER_ROLES)
                    .orderByAsc(AgentDebateMessage::getRoundNo)
                    .orderByAsc(AgentDebateMessage::getCreatedOrder));
            if (messages != null) {
                for (AgentDebateMessage message : messages) {
                    ResearchCounterEvidence record = buildFromMessage(task, thesisId, agentRunPk, message, operator);
                    if (record != null) {
                        records.add(record);
                    }
                }
            }
        }
        if (records.isEmpty()) {
            log.info("草稿与辩论均无反方内容，未生成反方研究记录，taskId={}，thesisId={}", task.getPkId(), thesisId);
            return List.of();
        }
        counterEvidenceMapper.insertBatch(records);
        log.info("反方研究记录生成完成：taskId={}，thesisId={}，count={}，状态=UNCHECKED",
            task.getPkId(), thesisId, records.size());
        return records.stream().map(ResearchCounterEvidence::getPkId).toList();
    }

    private ResearchCounterEvidence buildFromQuestion(ResearchTask task, Long thesisId,
                                                      Map<String, Object> question, Long operator) {
        // 反方问题条目可能是字符串数组元素或对象；content 键兼容 content/question/text
        String content = JsonSafe.str(firstNonNull(firstNonNull(question.get("content"), question.get("question")), question.get("text")));
        if (StrUtil.isBlank(content)) {
            log.debug("反方问题条目缺少内容，跳过，taskId={}", task.getPkId());
            return null;
        }
        ResearchCounterEvidence record = newRecord(task, thesisId, operator);
        record.setCounterType(resolveType(JsonSafe.str(question, "counterType")));
        record.setContent(JsonSafe.truncate(content.trim(), CONTENT_MAX));
        record.setSourceRef(JsonSafe.truncate(JsonSafe.str(firstNonNull(question.get("sourceRef"), question.get("materialRef"))), 255));
        return record;
    }

    private ResearchCounterEvidence buildFromMessage(ResearchTask task, Long thesisId, Long agentRunPk,
                                                     AgentDebateMessage message, Long operator) {
        if (message == null || StrUtil.isBlank(message.getContent())) {
            return null;
        }
        ResearchCounterEvidence record = newRecord(task, thesisId, operator);
        record.setCounterType(CounterEvidenceType.COUNTER_EVIDENCE.name());
        record.setContent(JsonSafe.truncate(message.getContent().trim(), CONTENT_MAX));
        record.setSourceRef(JsonSafe.truncate(message.getCitations(), 255));
        record.setAgentRunPk(agentRunPk);
        record.setRemark(StrUtil.format("来自辩论角色 {}（第 {} 轮）反方观点",
            AgentRoleCode.descOf(message.getRoleCode()), message.getRoundNo()));
        return record;
    }

    private ResearchCounterEvidence newRecord(ResearchTask task, Long thesisId, Long operator) {
        ResearchCounterEvidence record = new ResearchCounterEvidence();
        record.setPkId(snowflake.nextId());
        record.setThesisId(thesisId);
        record.setResponseStatus(CounterResponseStatus.UNCHECKED.name());
        record.setCreateBy(operator);
        return record;
    }

    /**
     * 反方类型解析：合法枚举名（大小写不敏感）则用；"falsification"关键字归为证伪条件；缺省 COUNTER_EVIDENCE。
     */
    private String resolveType(String raw) {
        if (raw != null) {
            for (CounterEvidenceType type : CounterEvidenceType.values()) {
                if (type.name().equalsIgnoreCase(raw.trim())) {
                    return type.name();
                }
            }
            if (raw.toLowerCase().contains("falsification")) {
                return CounterEvidenceType.FALSIFICATION_CONDITION.name();
            }
        }
        return CounterEvidenceType.COUNTER_EVIDENCE.name();
    }

    private Object firstNonNull(Object a, Object b) {
        return a != null ? a : b;
    }
}
