package com.quantpf.research.screening;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.quantpf.domain.entity.QuantFeatureSnapshot;
import com.quantpf.domain.entity.ScreeningRun;
import com.quantpf.domain.enums.ScreeningRunStatus;
import com.quantpf.domain.enums.ScreeningTriggerSource;
import com.quantpf.domain.persistence.mapper.QuantFeatureSnapshotMapper;
import com.quantpf.domain.persistence.mapper.ScreeningRunMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 筛选运行记录器（《详设_2 落地指导》§2.3 ScreeningOrchestrator 留痕职责，详设2 §16.4 只增不改）。
 *
 * <p>职责：新建 RUNNING 运行（run_code="SR-"+雪花、固定范围/规则版本/时点）、完成回填计数、
 * 失败终态化。<b>重跑永远新建 Run，不覆写历史</b>——本类无任何按 runId 重置计数的方法。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ScreeningRunRecorder {

    /** 规则版本（v1：9 项硬门禁确定性规则） */
    public static final String RULE_VERSION = "v1-hard9";
    /** 评分版本（v1：四维 70 分证据计分） */
    public static final String SCORE_VERSION = "v1-dim4-70";
    /** 无时点快照可查时的 data_snapshot_id 哨兵值（列 NOT NULL；0 表示未冻结到快照，如实留痕） */
    private static final long SNAPSHOT_ID_NONE = 0L;

    private final ScreeningRunMapper runMapper;
    private final QuantFeatureSnapshotMapper featureSnapshotMapper;
    private final Snowflake snowflake;

    /**
     * 新建筛选运行（RUNNING）并落库。
     *
     * @param entryType     候选入口（CandidateEntryType 枚举名，调用方已校验）
     * @param assetScope    范围 JSON（空则记默认范围）
     * @param triggerSource 触发来源（非法/空则回落 MANUAL）
     * @param operatorId    操作人（可为 null=系统触发）
     * @return 已落库的运行记录
     */
    public ScreeningRun startRun(String entryType, String assetScope, String triggerSource, Long operatorId) {
        LocalDateTime now = LocalDateTime.now();
        ScreeningRun run = new ScreeningRun();
        run.setPkId(snowflake.nextId());
        run.setRunCode("SR-" + snowflake.nextId());
        run.setEntryType(entryType);
        run.setAssetScope(StrUtil.isBlank(assetScope) ? "{\"scope\":\"DEFAULT\"}" : assetScope);
        run.setTriggerSource(resolveTriggerSource(triggerSource));
        run.setRuleVersion(RULE_VERSION);
        run.setScoreVersion(SCORE_VERSION);
        run.setDataSnapshotId(resolveSnapshotId());
        run.setAsOfTime(now);
        run.setStatus(ScreeningRunStatus.RUNNING.name());
        run.setStartedAt(now);
        run.setCandidateCount(0);
        run.setRejectCount(0);
        run.setDeferCount(0);
        run.setCreateBy(operatorId);
        runMapper.insert(run);
        log.info("筛选运行已创建，runId={}，runCode={}，entryType={}，triggerSource={}，asOfTime={}，dataSnapshotId={}",
            run.getPkId(), run.getRunCode(), entryType, run.getTriggerSource(), now, run.getDataSnapshotId());
        return run;
    }

    /**
     * 完成回填：COMPLETED + 三类计数 + finished_at。
     */
    public void complete(Long runId, int candidateCount, int rejectCount, int deferCount) {
        runMapper.update(null, new LambdaUpdateWrapper<ScreeningRun>()
            .eq(ScreeningRun::getPkId, runId)
            .set(ScreeningRun::getStatus, ScreeningRunStatus.COMPLETED.name())
            .set(ScreeningRun::getCandidateCount, candidateCount)
            .set(ScreeningRun::getRejectCount, rejectCount)
            .set(ScreeningRun::getDeferCount, deferCount)
            .set(ScreeningRun::getFinishedAt, LocalDateTime.now()));
        log.info("筛选运行完成，runId={}，入选={}，淘汰={}，暂缓={}", runId, candidateCount, rejectCount, deferCount);
    }

    /**
     * 失败终态化：FAILED + finished_at + 失败原因（截断至 remark 列宽）。
     */
    public void fail(Long runId, String errorMessage) {
        runMapper.update(null, new LambdaUpdateWrapper<ScreeningRun>()
            .eq(ScreeningRun::getPkId, runId)
            .set(ScreeningRun::getStatus, ScreeningRunStatus.FAILED.name())
            .set(ScreeningRun::getFinishedAt, LocalDateTime.now())
            .set(ScreeningRun::getRemark, StrUtil.maxLength(errorMessage, 480)));
        log.error("筛选运行失败，runId={}，原因={}", runId, errorMessage);
    }

    /**
     * 触发来源安全解析：非法/空值回落 MANUAL（不抛异常、不写脏枚举值）。
     */
    private String resolveTriggerSource(String triggerSource) {
        if (StrUtil.isBlank(triggerSource)) {
            return ScreeningTriggerSource.MANUAL.name();
        }
        for (ScreeningTriggerSource source : ScreeningTriggerSource.values()) {
            if (source.name().equals(triggerSource)) {
                return source.name();
            }
        }
        log.warn("非法触发来源 {}，回落 MANUAL", triggerSource);
        return ScreeningTriggerSource.MANUAL.name();
    }

    /**
     * 时点快照解析：取最新量价特征快照 pk；查不到时用哨兵 0（列 NOT NULL，如实表示未冻结到快照）。
     */
    private Long resolveSnapshotId() {
        try {
            QuantFeatureSnapshot latest = featureSnapshotMapper.selectOne(
                new LambdaQueryWrapper<QuantFeatureSnapshot>()
                    .isNotNull(QuantFeatureSnapshot::getPkId)
                    .orderByDesc(QuantFeatureSnapshot::getCreateTime)
                    .last("LIMIT 1"));
            return latest == null || latest.getPkId() == null ? SNAPSHOT_ID_NONE : latest.getPkId();
        } catch (Exception e) {
            log.warn("时点快照解析失败，使用哨兵值 {}（筛选继续，宁严勿假由门禁兜底）", SNAPSHOT_ID_NONE, e);
            return SNAPSHOT_ID_NONE;
        }
    }
}
