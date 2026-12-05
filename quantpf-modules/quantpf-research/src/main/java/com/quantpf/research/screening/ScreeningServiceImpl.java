package com.quantpf.research.screening;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.quantpf.domain.bo.ScreeningTriggerBo;
import com.quantpf.domain.entity.CandidateAssessment;
import com.quantpf.domain.entity.ScreeningRun;
import com.quantpf.domain.enums.CandidateEntryType;
import com.quantpf.domain.enums.CandidateStage;
import com.quantpf.domain.enums.RejectReasonCode;
import com.quantpf.domain.enums.ScreeningResultType;
import com.quantpf.domain.enums.ScreeningRunStatus;
import com.quantpf.domain.enums.ScreeningTriggerSource;
import com.quantpf.domain.enums.SubjectType;
import com.quantpf.domain.persistence.mapper.CandidateAssessmentMapper;
import com.quantpf.domain.persistence.mapper.ScreeningRunMapper;
import com.quantpf.domain.vo.CandidateAssessmentVo;
import com.quantpf.domain.vo.ScreeningRunVo;
import com.quantpf.research.support.AuditUsers;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Collectors;

/**
 * 筛选服务实现（《详设_2 落地指导》§2.3 ScreeningOrchestrator）。
 *
 * <p>触发流程：校验入口 → 新建 ScreeningRun（RUNNING，固定范围/规则版本/时点，落库）→
 * Spring 注入 {@code List<EntryScreeningStrategy>} 建 EnumMap 路由（开闭原则，新增入口零改动）→
 * 提交异步执行（触发接口立即返回 runId）→ 异步体捕获一切异常并终态化 run（FAILED），不泄漏到调用方。</p>
 *
 * <p>重跑永远新建 Run，不覆写历史（只增不改，详设2 §16.4）。查询分页统一 PageQuery/PageResult。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
public class ScreeningServiceImpl implements IScreeningService {

    private final ScreeningRunMapper runMapper;
    private final CandidateAssessmentMapper assessmentMapper;
    private final ScreeningRunRecorder runRecorder;
    private final Executor screeningExecutor;
    private final Map<CandidateEntryType, EntryScreeningStrategy> strategyMap;

    public ScreeningServiceImpl(ScreeningRunMapper runMapper,
                                CandidateAssessmentMapper assessmentMapper,
                                ScreeningRunRecorder runRecorder,
                                List<EntryScreeningStrategy> strategies,
                                @org.springframework.beans.factory.annotation.Qualifier("screeningExecutor")
                                Executor screeningExecutor) {
        this.runMapper = runMapper;
        this.assessmentMapper = assessmentMapper;
        this.runRecorder = runRecorder;
        this.screeningExecutor = screeningExecutor;
        // 策略路由表：按 entryType 建 EnumMap；重复注册在启动期暴露（fail-fast）
        this.strategyMap = new EnumMap<>(CandidateEntryType.class);
        if (CollUtil.isNotEmpty(strategies)) {
            for (EntryScreeningStrategy strategy : strategies) {
                if (strategy == null || strategy.entryType() == null) {
                    continue;
                }
                EntryScreeningStrategy dup = this.strategyMap.put(strategy.entryType(), strategy);
                if (dup != null) {
                    throw new IllegalStateException("筛选入口策略重复注册：" + strategy.entryType());
                }
            }
        }
        log.info("筛选策略路由初始化完成，已注册入口={}", this.strategyMap.keySet());
    }

    @Override
    public Long triggerScreening(ScreeningTriggerBo bo) {
        if (bo == null || StrUtil.isBlank(bo.getEntryType())) {
            throw new ServiceException("候选入口不能为空");
        }
        CandidateEntryType entryType = parseEntryType(bo.getEntryType());
        if (entryType == CandidateEntryType.EVENT_NEWS) {
            throw new ServiceException("新闻/消息仅查询，不自动分析或触发事件候选筛选");
        }
        ScreeningScope.parse(bo.getAssetScope());
        EntryScreeningStrategy strategy = strategyMap.get(entryType);
        if (strategy == null) {
            throw new ServiceException("未注册的候选入口筛选策略：" + entryType.name());
        }
        // 操作人在触发线程捕获（异步执行线程无登录上下文）
        Long operatorId = AuditUsers.currentUserOrNull();
        // 新建 Run（RUNNING）：固定范围/规则版本/时点；重跑永远新建，不覆写历史
        ScreeningRun run = runRecorder.startRun(entryType.name(), bo.getAssetScope(),
            StrUtil.blankToDefault(bo.getTriggerSource(), ScreeningTriggerSource.MANUAL.name()), operatorId);
        ScreeningContext ctx = new ScreeningContext(run, operatorId);

        // 异步执行：触发接口立即返回 runId；异步体自捕获异常并终态化 run。
        // 线程池饱和快速拒绝时同步终态化 FAILED，不产生悬挂 RUNNING 运行。
        try {
            screeningExecutor.execute(() -> executeScreening(strategy, ctx));
        } catch (RejectedExecutionException e) {
            log.error("筛选执行线程池饱和，运行终态化 FAILED，runId={}，runCode={}", run.getPkId(), run.getRunCode(), e);
            runRecorder.fail(run.getPkId(), "筛选执行资源饱和，请稍后重跑（重跑将新建运行）");
            throw new ServiceException("筛选执行资源饱和，本次运行已置 FAILED，请稍后重试");
        }
        return run.getPkId();
    }

    /**
     * 异步执行体：策略筛选 + 全异常兜底终态化（FAILED），异常绝不外泄到线程池。
     */
    private void executeScreening(EntryScreeningStrategy strategy, ScreeningContext ctx) {
        try {
            strategy.screen(ctx);
        } catch (Exception e) {
            log.error("筛选运行异常终态化，runId={}，runCode={}，entryType={}",
                ctx.runId(), ctx.runCode(), strategy.entryType(), e);
            try {
                runRecorder.fail(ctx.runId(), "筛选异常：" + e.getMessage());
            } catch (Exception inner) {
                log.error("筛选运行终态化失败，runId={}", ctx.runId(), inner);
            }
        }
    }

    /**
     * 候选入口安全解析（非法值抛 ServiceException，不吞错）。
     */
    private CandidateEntryType parseEntryType(String raw) {
        String upper = raw.trim().toUpperCase();
        for (CandidateEntryType type : CandidateEntryType.values()) {
            if (type.name().equals(upper)) {
                return type;
            }
        }
        throw new ServiceException("非法候选入口：" + raw);
    }

    @Override
    public PageResult<ScreeningRunVo> queryRunPage(String entryType, String status, PageQuery pageQuery) {
        LambdaQueryWrapper<ScreeningRun> wrapper = new LambdaQueryWrapper<ScreeningRun>()
            .eq(StrUtil.isNotBlank(entryType), ScreeningRun::getEntryType, entryType)
            .eq(StrUtil.isNotBlank(status), ScreeningRun::getStatus, status)
            .orderByDesc(ScreeningRun::getAsOfTime);
        Page<ScreeningRun> page = runMapper.selectPage(pageQuery.build(), wrapper);
        List<ScreeningRunVo> rows = page.getRecords().stream().map(this::toRunVo).collect(Collectors.toList());
        return PageResult.build(rows, page.getTotal());
    }

    @Override
    public ScreeningRunVo queryRunById(Long pkId) {
        ScreeningRun entity = pkId == null ? null : runMapper.selectById(pkId);
        return entity == null ? null : toRunVo(entity);
    }

    @Override
    public PageResult<CandidateAssessmentVo> queryAssessmentPage(Long screeningRunId, String resultType,
                                                                 PageQuery pageQuery) {
        LambdaQueryWrapper<CandidateAssessment> wrapper = new LambdaQueryWrapper<CandidateAssessment>()
            .eq(screeningRunId != null, CandidateAssessment::getScreeningRunId, screeningRunId)
            .eq(StrUtil.isNotBlank(resultType), CandidateAssessment::getResultType, resultType)
            // 入选排序优先（rank_within_run 升序，NULL 靠后），其次按主键倒序
            .orderByAsc(CandidateAssessment::getRankWithinRun)
            .orderByDesc(CandidateAssessment::getPkId);
        Page<CandidateAssessment> page = assessmentMapper.selectPage(pageQuery.build(), wrapper);
        List<CandidateAssessmentVo> rows = page.getRecords().stream()
            .map(this::toAssessmentVo).collect(Collectors.toList());
        return PageResult.build(rows, page.getTotal());
    }

    @Override
    public CandidateAssessmentVo queryAssessmentById(Long pkId) {
        CandidateAssessment entity = pkId == null ? null : assessmentMapper.selectById(pkId);
        return entity == null ? null : toAssessmentVo(entity);
    }

    private ScreeningRunVo toRunVo(ScreeningRun source) {
        ScreeningRunVo vo = new ScreeningRunVo();
        BeanUtils.copyProperties(source, vo);
        vo.setEntryTypeText(CandidateEntryType.descOf(source.getEntryType()));
        vo.setTriggerSourceText(ScreeningTriggerSource.descOf(source.getTriggerSource()));
        vo.setStatusText(ScreeningRunStatus.descOf(source.getStatus()));
        return vo;
    }

    private CandidateAssessmentVo toAssessmentVo(CandidateAssessment source) {
        CandidateAssessmentVo vo = new CandidateAssessmentVo();
        BeanUtils.copyProperties(source, vo);
        vo.setSubjectTypeText(SubjectType.descOf(source.getSubjectType()));
        vo.setStageText(CandidateStage.descOf(source.getStage()));
        vo.setResultTypeText(ScreeningResultType.descOf(source.getResultType()));
        vo.setReasonCodeText(RejectReasonCode.descOf(source.getReasonCode()));
        return vo;
    }
}
