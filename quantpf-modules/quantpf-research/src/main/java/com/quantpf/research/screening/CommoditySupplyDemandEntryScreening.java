package com.quantpf.research.screening;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.enums.CandidateEntryType;
import com.quantpf.domain.enums.InstrumentStatus;
import com.quantpf.domain.enums.ResearchAssetType;
import com.quantpf.domain.enums.SubjectType;
import com.quantpf.domain.persistence.mapper.CandidateAssessmentMapper;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.research.card.ResearchCardBuilder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 商品供需入口筛选（《详设_2 落地指导》§2.2 screening/ 四入口策略之一）。
 *
 * <p>范围 = 模块一在标（ACTIVE）期货标的。v1 务实实现：供需研究链数据以既有
 * claims/thesis/predictions（按 subject_ref 关联）为准——供需矛盾不成立或数据不足的维度
 * 由硬门禁与评分器如实标记（SUPPLY_DEMAND_CONFLICT/DATA_INSUFFICIENT），不给默认分、不制造机会。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
public class CommoditySupplyDemandEntryScreening extends AbstractEntryScreening {

    private final InstrumentMapper instrumentMapper;

    public CommoditySupplyDemandEntryScreening(HardGateEvaluator hardGateEvaluator,
                                               ResearchScoreCalculator scoreCalculator,
                                               ResearchChainLoader chainLoader,
                                               ScreeningRunRecorder runRecorder,
                                               ResearchCardBuilder cardBuilder,
                                               CandidateAssessmentMapper assessmentMapper,
                                               Snowflake snowflake,
                                               InstrumentMapper instrumentMapper) {
        super(hardGateEvaluator, scoreCalculator, chainLoader, runRecorder, cardBuilder, assessmentMapper, snowflake);
        this.instrumentMapper = instrumentMapper;
    }

    @Override
    public CandidateEntryType entryType() {
        return CandidateEntryType.COMMODITY_SUPPLY_DEMAND;
    }

    @Override
    protected List<ScreeningSubject> collectSubjects(ScreeningContext ctx) {
        LambdaQueryWrapper<InstrumentEntity> query = new LambdaQueryWrapper<InstrumentEntity>()
            .eq(InstrumentEntity::getProductType, "FUTURE")
            .eq(InstrumentEntity::getStatus, InstrumentStatus.ACTIVE.name())
            .le(InstrumentEntity::getCreatedAt, ctx.getRun().getAsOfTime())
            .orderByAsc(InstrumentEntity::getId).last("LIMIT " + (MAX_SUBJECTS_PER_RUN + 1));
        ScreeningScope.parse(ctx.getRun().getAssetScope()).apply(query);
        List<InstrumentEntity> instruments = instrumentMapper.selectList(query);
        if (CollUtil.isEmpty(instruments)) {
            log.info("商品供需入口无在标期货，runId={}，范围主体数=0（正常完成，不制造机会）", ctx.runId());
            return List.of();
        }
        List<ScreeningSubject> subjects = new ArrayList<>(instruments.size());
        for (InstrumentEntity instrument : instruments) {
            if (instrument == null || instrument.getId() == null) {
                continue;
            }
            ScreeningSubject subject = new ScreeningSubject();
            subject.setSubjectType(SubjectType.INSTRUMENT.name());
            subject.setSubjectRef(instrument.getId());
            subject.setInstrument(instrument);
            subject.setAssetType(ResearchAssetType.FUTURES.name());
            subjects.add(subject);
        }
        return subjects;
    }

    @Override
    protected void doResearch(ScreeningContext ctx, ScreeningSubject subject) {
        // v1 务实实现：研究链数据已由 ResearchChainLoader 批量预载；
        // 供需平衡表/基差期限结构深研待模块一供需数据完备后在此扩展，当前不伪造缺失数据。
        subject.setAssetType(ResearchAssetType.FUTURES.name());
    }
}
