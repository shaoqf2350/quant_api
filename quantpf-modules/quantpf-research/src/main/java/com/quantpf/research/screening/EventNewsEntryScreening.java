package com.quantpf.research.screening;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.ResearchEvent;
import com.quantpf.domain.enums.CandidateEntryType;
import com.quantpf.domain.enums.ResearchAssetType;
import com.quantpf.domain.enums.ResearchEventStatus;
import com.quantpf.domain.enums.SubjectType;
import com.quantpf.domain.persistence.mapper.CandidateAssessmentMapper;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.ResearchEventMapper;
import com.quantpf.research.card.ResearchCardBuilder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 事件新闻入口筛选（《详设_2 落地指导》§2.2 screening/ 四入口策略之一）。
 *
 * <p>范围 = 近期（7 天内）已发布（PUBLISHED）ResearchEvent 关联主体。v1 务实实现：
 * 主体身份按事件 subject_type=INSTRUMENT 且 subject_id 可查解析；解析不到标的的事件跳过并留痕
 * （门禁会对已收集主体如实打 SUBJECT_UNRESOLVED，不制造机会）。研究方向由事件 direction
 * 确定性归一（BULLISH→LONG / BEARISH→SHORT），其余方向语义按未知处理（门禁 DATA_INSUFFICIENT）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
public class EventNewsEntryScreening extends AbstractEntryScreening {

    /** 近期已发布事件回看天数 */
    private static final int EVENT_LOOKBACK_DAYS = 7;

    private final ResearchEventMapper eventMapper;
    private final InstrumentMapper instrumentMapper;

    public EventNewsEntryScreening(HardGateEvaluator hardGateEvaluator,
                                   ResearchScoreCalculator scoreCalculator,
                                   ResearchChainLoader chainLoader,
                                   ScreeningRunRecorder runRecorder,
                                   ResearchCardBuilder cardBuilder,
                                   CandidateAssessmentMapper assessmentMapper,
                                   Snowflake snowflake,
                                   ResearchEventMapper eventMapper,
                                   InstrumentMapper instrumentMapper) {
        super(hardGateEvaluator, scoreCalculator, chainLoader, runRecorder, cardBuilder, assessmentMapper, snowflake);
        this.eventMapper = eventMapper;
        this.instrumentMapper = instrumentMapper;
    }

    @Override
    public CandidateEntryType entryType() {
        return CandidateEntryType.EVENT_NEWS;
    }

    @Override
    protected List<ScreeningSubject> collectSubjects(ScreeningContext ctx) {
        LocalDateTime asOf = ctx.getRun().getAsOfTime() == null ? LocalDateTime.now() : ctx.getRun().getAsOfTime();
        List<ResearchEvent> events = eventMapper.selectList(new LambdaQueryWrapper<ResearchEvent>()
            .eq(ResearchEvent::getStatus, ResearchEventStatus.PUBLISHED.name())
            .ge(ResearchEvent::getCreateTime, asOf.minusDays(EVENT_LOOKBACK_DAYS))
            .orderByDesc(ResearchEvent::getCreateTime)
            .last("LIMIT " + MAX_SUBJECTS_PER_RUN));
        if (CollUtil.isEmpty(events)) {
            log.info("事件新闻入口无近期已发布事件，runId={}，范围主体数=0（正常完成，不制造机会）", ctx.runId());
            return List.of();
        }

        // 批量解析标的身份（防 N+1）：仅 subject_type=INSTRUMENT 且 subject_id 非空可解析
        List<Long> instrumentIds = events.stream()
            .filter(event -> SubjectType.INSTRUMENT.name().equals(event.getSubjectType()) && event.getSubjectId() != null)
            .map(ResearchEvent::getSubjectId)
            .distinct()
            .toList();
        Map<Long, InstrumentEntity> instrumentMap = new HashMap<>();
        if (!instrumentIds.isEmpty()) {
            for (InstrumentEntity instrument : instrumentMapper.selectBatchIds(instrumentIds)) {
                if (instrument != null && instrument.getId() != null) {
                    instrumentMap.put(instrument.getId(), instrument);
                }
            }
        }

        List<ScreeningSubject> subjects = new ArrayList<>(events.size());
        for (ResearchEvent event : events) {
            ScreeningSubject subject = new ScreeningSubject();
            subject.setResearchEvent(event);
            subject.setSubjectType(StrUtil.blankToDefault(event.getSubjectType(), SubjectType.MATERIAL.name()));
            subject.setSubjectRef(event.getSubjectId() != null ? event.getSubjectId() : event.getPkId());
            subject.setLatestDataTime(event.getCreateTime());
            subject.setDirection(normalizeDirection(event.getDirection()));
            InstrumentEntity instrument = event.getSubjectId() == null ? null : instrumentMap.get(event.getSubjectId());
            subject.setInstrument(instrument);
            subject.setAssetType(resolveAssetType(instrument));
            if (instrument == null) {
                log.info("事件主体标的身份未解析，进入门禁如实淘汰，runId={}，eventCode={}，subjectType={}，subjectId={}",
                    ctx.runId(), event.getEventCode(), event.getSubjectType(), event.getSubjectId());
            }
            subjects.add(subject);
        }
        return subjects;
    }

    @Override
    protected void doResearch(ScreeningContext ctx, ScreeningSubject subject) {
        // v1 务实实现：研究链数据（claims/thesis/predictions/counterEvidences）已由 ResearchChainLoader
        // 批量预载（含 event.thesisId 优先归属）；此处仅做防御性归一，不伪造缺失数据。
        if (StrUtil.isBlank(subject.getAssetType())) {
            subject.setAssetType(resolveAssetType(subject.getInstrument()));
        }
        if (StrUtil.isBlank(subject.getDirection()) && subject.getResearchEvent() != null) {
            subject.setDirection(normalizeDirection(subject.getResearchEvent().getDirection()));
        }
    }

    /**
     * 事件方向确定性归一：BULLISH→LONG、BEARISH→SHORT、已是 LONG/SHORT 原样；其余按未知（null）。
     */
    private String normalizeDirection(String raw) {
        if (StrUtil.isBlank(raw)) {
            return null;
        }
        String upper = raw.toUpperCase();
        return switch (upper) {
            case "BULLISH", "LONG" -> "LONG";
            case "BEARISH", "SHORT" -> "SHORT";
            case "NEUTRAL" -> "NEUTRAL";
            default -> {
                log.debug("事件方向 {} 不在一期归一边界，按未知处理", raw);
                yield null;
            }
        };
    }

    /**
     * 资产类型推导：模块一品种类型 STOCK→STOCK、FUTURE→FUTURES；不可推导返回 null（不伪造）。
     */
    private String resolveAssetType(InstrumentEntity instrument) {
        if (instrument == null || StrUtil.isBlank(instrument.getProductType())) {
            return null;
        }
        String productType = instrument.getProductType().toUpperCase();
        if ("STOCK".equals(productType)) {
            return ResearchAssetType.STOCK.name();
        }
        if ("FUTURE".equals(productType) || "FUTURES".equals(productType)) {
            return ResearchAssetType.FUTURES.name();
        }
        return null;
    }
}
