package com.quantpf.research.fact;

import com.quantpf.domain.entity.AiResearchDraft;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.research.chain.CounterEvidenceService;
import com.quantpf.research.chain.PredictionService;
import com.quantpf.research.chain.ThesisService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 事实链组装器（《详设_2 代码落地指导文档》§1.6：校验通过 → Spring Boot 生成/推进
 * claim、thesis、prediction、counter_evidence）。
 *
 * <p>只接受<strong>六重校验通过</strong>的草稿（调用方 ResearchTaskExecutor 保证）；
 * 组装顺序：解释（thesis）→ 事实主张（claim，挂 thesis_id，决策 J2）→ 条件式预测
 * （prediction，挂 thesis）→ 反方研究（counter_evidence，挂 thesis）。
 * 缺省无对应输出时允许返回 null/空；发生真实错误则整体事务回滚，不伪报完整组装成功。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FactChainAssembler {

    private final ThesisService thesisService;
    private final ClaimService claimService;
    private final PredictionService predictionService;
    private final CounterEvidenceService counterEvidenceService;

    /**
     * 从校验通过的草稿组装研究事实链。
     *
     * @param task       研究任务（非空）
     * @param draft      六重校验通过的 AI 草稿（非空）
     * @param outputs    解析后的 Dify outputs（不可信输入，子服务内部逐层判空）
     * @param agentRunPk 关联辩论运行主键（可空；反方研究提取 BEAR/RISK 角色发言用）
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void assemble(ResearchTask task, AiResearchDraft draft, Map<String, Object> outputs, Long agentRunPk) {
        Long thesisId = thesisService.createFromDraft(task, draft, outputs);
        List<Long> claimIds = claimService.createFromValidatedDraft(task, draft, thesisId);
        Long predictionId = predictionService.createFromDraft(task, draft, thesisId, outputs);
        List<Long> counterIds = counterEvidenceService.createFromDraft(task, draft, thesisId, outputs, agentRunPk);
        log.info("事实链组装完成：taskId={}，draftId={}，thesisId={}，claims={}，predictionId={}，counterEvidences={}",
            task.getPkId(), draft.getPkId(), thesisId, claimIds.size(), predictionId, counterIds.size());
    }
}
