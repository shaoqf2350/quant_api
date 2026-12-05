package com.quantpf.research.screening;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.QuantFeatureSnapshot;
import com.quantpf.domain.enums.CandidateEntryType;
import com.quantpf.domain.enums.ResearchAssetType;
import com.quantpf.domain.enums.SubjectType;
import com.quantpf.domain.persistence.mapper.CandidateAssessmentMapper;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.QuantFeatureSnapshotMapper;
import com.quantpf.research.card.ResearchCardBuilder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 量价入口筛选（《详设_2 落地指导》§2.2 screening/ 四入口策略之一）。
 *
 * <p>范围 = 近期有量价特征快照（quantpf_quant_feature_snapshot）的标的，每标的取最新快照。
 * v1 务实实现：量价信号本身不构成研究结论——研究链数据（claims/thesis/predictions）不足的
 * 维度由硬门禁与评分器如实标记 DATA_INSUFFICIENT，不给默认分；无合格候选时 run 正常完成、
 * 计数为 0，严禁制造机会。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
public class PriceVolumeEntryScreening extends AbstractEntryScreening {

    /** 特征快照扫描上限（内存取每标的最新，防御性限界） */
    private static final int SNAPSHOT_SCAN_LIMIT = 1000;

    private final QuantFeatureSnapshotMapper featureSnapshotMapper;
    private final InstrumentMapper instrumentMapper;

    public PriceVolumeEntryScreening(HardGateEvaluator hardGateEvaluator,
                                     ResearchScoreCalculator scoreCalculator,
                                     ResearchChainLoader chainLoader,
                                     ScreeningRunRecorder runRecorder,
                                     ResearchCardBuilder cardBuilder,
                                     CandidateAssessmentMapper assessmentMapper,
                                     Snowflake snowflake,
                                     QuantFeatureSnapshotMapper featureSnapshotMapper,
                                     InstrumentMapper instrumentMapper) {
        super(hardGateEvaluator, scoreCalculator, chainLoader, runRecorder, cardBuilder, assessmentMapper, snowflake);
        this.featureSnapshotMapper = featureSnapshotMapper;
        this.instrumentMapper = instrumentMapper;
    }

    @Override
    public CandidateEntryType entryType() {
        return CandidateEntryType.PRICE_VOLUME;
    }

    @Override
    protected List<ScreeningSubject> collectSubjects(ScreeningContext ctx) {
        ScreeningScope scope = ScreeningScope.parse(ctx.getRun().getAssetScope());
        List<InstrumentEntity> scoped = instrumentMapper.selectList(scopedQuery(scope, ctx));
        if (scoped.size() > MAX_SUBJECTS_PER_RUN) {
            throw new org.dromara.common.core.exception.ServiceException("范围超过5000个标的，请缩小范围");
        }
        if (scoped.isEmpty()) { return List.of(); }
        List<QuantFeatureSnapshot> snapshots = new ArrayList<>();
        List<Long> scopedIds = scoped.stream().map(InstrumentEntity::getId).toList();
        for (List<Long> batch : CollUtil.split(scopedIds, 600)) {
            long cursor = 0L;
            while (true) {
                List<QuantFeatureSnapshot> page = featureSnapshotMapper.selectList(new LambdaQueryWrapper<QuantFeatureSnapshot>()
                    .in(QuantFeatureSnapshot::getInstrumentId, batch)
                    .gt(QuantFeatureSnapshot::getPkId, cursor)
                    .le(QuantFeatureSnapshot::getCreateTime, ctx.getRun().getAsOfTime())
                    .le(QuantFeatureSnapshot::getMarketLocalDate, ctx.getRun().getAsOfTime().toLocalDate())
                    .eq(QuantFeatureSnapshot::getTimeframe, "DAY")
                    .orderByAsc(QuantFeatureSnapshot::getPkId).last("LIMIT 1000"));
                snapshots.addAll(page);
                if (page.size() < 1000) { break; }
                cursor = page.getLast().getPkId();
            }
        }
        snapshots.sort(java.util.Comparator.comparing(QuantFeatureSnapshot::getMarketLocalDate)
            .thenComparing(QuantFeatureSnapshot::getCreateTime).reversed());
        if (CollUtil.isEmpty(snapshots)) {
            log.info("量价入口无特征快照数据，runId={}，范围主体数=0（正常完成，不制造机会）", ctx.runId());
            return List.of();
        }

        // 每标的取最新快照（列表已按 create_time 倒序，putIfAbsent 即最新）
        Map<Long, QuantFeatureSnapshot> latestByInstrument = new HashMap<>();
        for (QuantFeatureSnapshot snapshot : snapshots) {
            if (snapshot != null && snapshot.getInstrumentId() != null) {
                latestByInstrument.putIfAbsent(snapshot.getInstrumentId(), snapshot);
            }
        }
        if (latestByInstrument.isEmpty()) {
            return List.of();
        }

        // 批量解析标的身份（防 N+1）
        List<Long> instrumentIds = new ArrayList<>(latestByInstrument.keySet());
        Map<Long, InstrumentEntity> instrumentMap = new HashMap<>();
        for (List<Long> batch : CollUtil.split(instrumentIds, 600)) {
            for (InstrumentEntity instrument : instrumentMapper.selectBatchIds(batch)) {
                if (instrument != null && instrument.getId() != null) {
                    instrumentMap.put(instrument.getId(), instrument);
                }
            }
        }

        List<ScreeningSubject> subjects = new ArrayList<>();
        for (Map.Entry<Long, QuantFeatureSnapshot> entry : latestByInstrument.entrySet()) {
            if (subjects.size() >= MAX_SUBJECTS_PER_RUN) {
                break;
            }
            InstrumentEntity instrument = instrumentMap.get(entry.getKey());
            QuantFeatureSnapshot snapshot = entry.getValue();
            ScreeningSubject subject = new ScreeningSubject();
            subject.setSubjectType(SubjectType.INSTRUMENT.name());
            subject.setSubjectRef(entry.getKey());
            subject.setInstrument(instrument);
            subject.setFeatureSnapshot(snapshot);
            subject.setAssetType(resolveAssetType(instrument));
            subject.setLatestDataTime(snapshot.getCreateTime());
            subjects.add(subject);
        }
        return subjects;
    }

    private LambdaQueryWrapper<InstrumentEntity> scopedQuery(ScreeningScope scope, ScreeningContext ctx) {
        LambdaQueryWrapper<InstrumentEntity> query = new LambdaQueryWrapper<InstrumentEntity>()
            .eq(InstrumentEntity::getStatus, "ACTIVE")
            .le(InstrumentEntity::getCreatedAt, ctx.getRun().getAsOfTime())
            .orderByAsc(InstrumentEntity::getId).last("LIMIT " + (MAX_SUBJECTS_PER_RUN + 1));
        scope.apply(query);
        return query;
    }

    @Override
    protected void doResearch(ScreeningContext ctx, ScreeningSubject subject) {
        // v1 务实实现：量价特征仅提供快照引用与新鲜度证据；方向/周期须来自结构化研究链
        // （prediction.direction/forecast_horizon 由门禁与组卡确定性推导），此处不伪造信号结论。
        if (StrUtil.isBlank(subject.getAssetType())) {
            subject.setAssetType(resolveAssetType(subject.getInstrument()));
        }
    }

    /**
     * 资产类型推导：STOCK→STOCK、FUTURE→FUTURES；不可推导返回 null（表达合法性门禁按 DATA_INSUFFICIENT 处理）。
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
