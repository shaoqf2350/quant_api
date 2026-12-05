package com.quantpf.research.screening;

import cn.hutool.core.collection.CollUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.MarketState;
import com.quantpf.domain.entity.ResearchClaim;
import com.quantpf.domain.entity.ResearchCounterEvidence;
import com.quantpf.domain.entity.ResearchPrediction;
import com.quantpf.domain.entity.ResearchThesis;
import com.quantpf.domain.persistence.mapper.MarketStateMapper;
import com.quantpf.domain.persistence.mapper.ResearchClaimMapper;
import com.quantpf.domain.persistence.mapper.ResearchCounterEvidenceMapper;
import com.quantpf.domain.persistence.mapper.ResearchPredictionMapper;
import com.quantpf.domain.persistence.mapper.ResearchThesisMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 研究链数据批量预载器（《详设_2 落地指导》§2.1.3 查询次数控制：列表批量组装防 N+1）。
 *
 * <p>对一次筛选收集到的全部主体，用固定次数的 IN 批量查询（超 600 自动分批，Hutool CollUtil.split）
 * 装载 claims/thesis/predictions/counterEvidences/marketState，并计算主体最近数据时点。
 * 查不到的数据保持 null/空——缺失由硬门禁与评分器如实标记，不得补默认值。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResearchChainLoader {

    /** IN 查询单批上限（详设落地要求：超 600 分批） */
    private static final int IN_BATCH_SIZE = 600;

    private final ResearchClaimMapper claimMapper;
    private final ResearchThesisMapper thesisMapper;
    private final ResearchPredictionMapper predictionMapper;
    private final ResearchCounterEvidenceMapper counterEvidenceMapper;
    private final MarketStateMapper marketStateMapper;

    /**
     * 为主体列表批量预载研究链数据（就地填充 subject 字段）。
     *
     * @param subjects 主体列表（collectSubjects 已填基础身份；null/空安全）
     */
    public void preload(List<ScreeningSubject> subjects, LocalDateTime asOf) {
        java.util.Objects.requireNonNull(asOf, "研究时点必填");
        if (CollUtil.isEmpty(subjects)) {
            return;
        }
        // 1. 事实主张：按 subject_ref IN 批量取回后按主体分组
        List<Long> subjectRefs = subjects.stream()
            .map(ScreeningSubject::getSubjectRef)
            .filter(Objects::nonNull)
            .distinct()
            .collect(Collectors.toList());
        Map<Long, List<ResearchClaim>> claimsBySubject = new HashMap<>();
        for (List<Long> batch : CollUtil.split(subjectRefs, IN_BATCH_SIZE)) {
            if (CollUtil.isEmpty(batch)) {
                continue;
            }
            List<ResearchClaim> claims = claimMapper.selectList(new LambdaQueryWrapper<ResearchClaim>()
                .in(ResearchClaim::getSubjectRef, batch)
                .le(ResearchClaim::getAvailableAt, asOf)
                .le(ResearchClaim::getCreateTime, asOf)
                .le(ResearchClaim::getUpdateTime, asOf)
                .orderByDesc(ResearchClaim::getPkId));
            for (ResearchClaim claim : claims) {
                if (claim != null && claim.getSubjectRef() != null) {
                    claimsBySubject.computeIfAbsent(claim.getSubjectRef(), k -> new ArrayList<>()).add(claim);
                }
            }
        }

        // 2. 解释：claim.thesisId 与事件 thesisId 合并去重后批量取回
        List<Long> thesisIds = new ArrayList<>();
        claimsBySubject.values().forEach(list -> list.forEach(claim -> {
            if (claim.getThesisId() != null) {
                thesisIds.add(claim.getThesisId());
            }
        }));
        subjects.forEach(subject -> {
            if (subject.getResearchEvent() != null && subject.getResearchEvent().getThesisId() != null) {
                thesisIds.add(subject.getResearchEvent().getThesisId());
            }
        });
        Map<Long, ResearchThesis> thesisMap = new HashMap<>();
        List<Long> distinctThesisIds = thesisIds.stream().filter(Objects::nonNull).distinct()
            .collect(Collectors.toList());
        for (List<Long> batch : CollUtil.split(distinctThesisIds, IN_BATCH_SIZE)) {
            if (CollUtil.isEmpty(batch)) {
                continue;
            }
            thesisMapper.selectList(new LambdaQueryWrapper<ResearchThesis>()
                    .in(ResearchThesis::getPkId, batch)
                    .le(ResearchThesis::getAsOfTime, asOf).le(ResearchThesis::getCreateTime, asOf)
                    .le(ResearchThesis::getUpdateTime, asOf))
                .forEach(thesis -> {
                    if (thesis != null && thesis.getPkId() != null) {
                        thesisMap.put(thesis.getPkId(), thesis);
                    }
                });
        }

        // 3. 预测与反方研究：按 thesisId IN 批量取回后分组
        Map<Long, List<ResearchPrediction>> predictionsByThesis = new HashMap<>();
        Map<Long, List<ResearchCounterEvidence>> countersByThesis = new HashMap<>();
        for (List<Long> batch : CollUtil.split(distinctThesisIds, IN_BATCH_SIZE)) {
            if (CollUtil.isEmpty(batch)) {
                continue;
            }
            predictionMapper.selectList(new LambdaQueryWrapper<ResearchPrediction>()
                    .in(ResearchPrediction::getThesisId, batch)
                    .le(ResearchPrediction::getCreateTime, asOf))
                .forEach(prediction -> {
                    if (prediction != null && prediction.getThesisId() != null) {
                        predictionsByThesis.computeIfAbsent(prediction.getThesisId(), k -> new ArrayList<>())
                            .add(prediction);
                    }
                });
            counterEvidenceMapper.selectList(new LambdaQueryWrapper<ResearchCounterEvidence>()
                    .in(ResearchCounterEvidence::getThesisId, batch)
                    .le(ResearchCounterEvidence::getCreateTime, asOf))
                .forEach(counter -> {
                    if (counter != null && counter.getThesisId() != null) {
                        countersByThesis.computeIfAbsent(counter.getThesisId(), k -> new ArrayList<>())
                            .add(counter);
                    }
                });
        }

        // 4. 最新市场状态：按 instrument_id IN 批量取回，内存取每标的首条（按市场日期倒序）
        List<Long> instrumentIds = subjects.stream()
            .map(ScreeningSubject::getInstrument)
            .filter(Objects::nonNull)
            .map(instrument -> instrument.getId())
            .filter(Objects::nonNull)
            .distinct()
            .collect(Collectors.toList());
        Map<Long, MarketState> latestStateByInstrument = new HashMap<>();
        for (List<Long> batch : CollUtil.split(instrumentIds, IN_BATCH_SIZE)) {
            if (CollUtil.isEmpty(batch)) {
                continue;
            }
            List<MarketState> states = marketStateMapper.selectList(new LambdaQueryWrapper<MarketState>()
                .in(MarketState::getInstrumentId, batch)
                .le(MarketState::getCreateTime, asOf)
                .le(MarketState::getMarketLocalDate, asOf.toLocalDate())
                .orderByDesc(MarketState::getMarketLocalDate));
            for (MarketState state : states) {
                if (state != null && state.getInstrumentId() != null) {
                    latestStateByInstrument.putIfAbsent(state.getInstrumentId(), state);
                }
            }
        }

        // 5. 就地回填 + 计算最近数据时点
        for (ScreeningSubject subject : subjects) {
            List<ResearchClaim> claims = claimsBySubject.getOrDefault(subject.getSubjectRef(), List.of());
            subject.setClaims(claims);
            ResearchThesis thesis = resolveThesis(subject, claims, thesisMap);
            subject.setThesis(thesis);
            if (thesis != null) {
                subject.setPredictions(predictionsByThesis.getOrDefault(thesis.getPkId(), List.of()));
                subject.setCounterEvidences(countersByThesis.getOrDefault(thesis.getPkId(), List.of()));
            }
            if (subject.getInstrument() != null && subject.getInstrument().getId() != null) {
                subject.setMarketState(latestStateByInstrument.get(subject.getInstrument().getId()));
            }
            subject.setLatestDataTime(computeLatestDataTime(subject));
        }
        log.debug("研究链批量预载完成，主体数={}，主张组数={}，解释数={}",
            subjects.size(), claimsBySubject.size(), thesisMap.size());
    }

    /**
     * 解释归属：事件入口优先取 event.thesisId，其次取首条带 thesisId 的主张。
     */
    private ResearchThesis resolveThesis(ScreeningSubject subject, List<ResearchClaim> claims,
                                         Map<Long, ResearchThesis> thesisMap) {
        if (subject.getResearchEvent() != null && subject.getResearchEvent().getThesisId() != null) {
            ResearchThesis fromEvent = thesisMap.get(subject.getResearchEvent().getThesisId());
            if (fromEvent != null) {
                return fromEvent;
            }
        }
        for (ResearchClaim claim : claims) {
            if (claim.getThesisId() != null && thesisMap.containsKey(claim.getThesisId())) {
                return thesisMap.get(claim.getThesisId());
            }
        }
        return null;
    }

    /**
     * 最近数据时点：主张 available_at/create_time、事件 create_time、特征快照 create_time、
     * 市场状态 create_time 的最大值；全空返回 null（新鲜度门禁按 DATA_INSUFFICIENT 处理）。
     */
    private LocalDateTime computeLatestDataTime(ScreeningSubject subject) {
        List<LocalDateTime> times = new ArrayList<>();
        times.add(subject.getLatestDataTime());
        for (ResearchClaim claim : safe(subject.getClaims())) {
            times.add(claim.getAvailableAt() != null ? claim.getAvailableAt() : claim.getCreateTime());
        }
        if (subject.getResearchEvent() != null) {
            times.add(subject.getResearchEvent().getCreateTime());
        }
        if (subject.getFeatureSnapshot() != null) {
            times.add(subject.getFeatureSnapshot().getCreateTime());
        }
        if (subject.getMarketState() != null) {
            times.add(subject.getMarketState().getCreateTime());
        }
        return times.stream().filter(Objects::nonNull).max(LocalDateTime::compareTo).orElse(null);
    }

    /**
     * null 安全列表包装（预载查询结果统一非空处理）。
     */
    private <T> List<T> safe(List<T> list) {
        return list == null ? List.of() : list;
    }
}
