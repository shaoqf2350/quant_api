package com.quantpf.research.agent;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.quantpf.domain.bo.AgentTaskSubmitBo;
import com.quantpf.domain.bo.ResearchTaskBo;
import com.quantpf.domain.entity.AgentDebateMessage;
import com.quantpf.domain.entity.AgentRun;
import com.quantpf.domain.entity.ResearchNotifyRecord;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.enums.AgentResearchMode;
import com.quantpf.domain.enums.AgentRoleCode;
import com.quantpf.domain.enums.AgentRunStatus;
import com.quantpf.domain.enums.AgentStance;
import com.quantpf.domain.enums.NotifyBizType;
import com.quantpf.domain.enums.NotifyChannel;
import com.quantpf.domain.enums.NotifySendStatus;
import com.quantpf.domain.enums.ResearchTaskStatus;
import com.quantpf.domain.enums.ResearchTaskType;
import com.quantpf.domain.persistence.mapper.AgentDebateMessageMapper;
import com.quantpf.domain.persistence.mapper.AgentRunMapper;
import com.quantpf.domain.persistence.mapper.ResearchNotifyRecordMapper;
import com.quantpf.domain.persistence.mapper.ResearchTaskMapper;
import com.quantpf.domain.vo.AgentDebateMessageVo;
import com.quantpf.domain.vo.AgentRunDetailVo;
import com.quantpf.domain.vo.AgentRunVo;
import com.quantpf.domain.vo.ResearchNotifyRecordVo;
import com.quantpf.research.config.ResearchProperties;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import com.quantpf.research.task.IResearchTaskService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 多智能体深度分析任务服务（《详设_2 代码落地指导文档》§2.3 AgentTaskService / §2.7-5/6、§3.2.2）。
 *
 * <p>提交：组装 taskType=TRADING_AGENTS_DEBATE / RISK_DEBATE（按 researchMode）、agent_required=1，
 * 复用任务服务创建 + 入队（执行经 Dify Workflow 触发 TA，<strong>不直连 TA 引擎</strong>）。
 * 查询：运行分页 / 详情聚合（run + 角色发言按 roundNo,createdOrder 排序 + 任务状态 + 通知记录，一次返回）。
 * 取消：运行未终结时置 CANCELLED 并联动取消研究任务。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentTaskService {

    private final AgentRunMapper agentRunMapper;
    private final AgentDebateMessageMapper messageMapper;
    private final ResearchNotifyRecordMapper notifyRecordMapper;
    private final ResearchTaskMapper taskMapper;
    private final IResearchTaskService taskService;
    private final ResearchProperties researchProperties;

    /**
     * 提交多智能体深度分析任务（引导式 ≤3 项核心输入：对象 + 问题 + 周期）。
     *
     * @param bo 提交表单（researchQuestion/researchPeriod/researchMode 必填）
     * @return 研究任务主键（幂等命中返回既有任务）
     */
    public Long submitAgentTask(AgentTaskSubmitBo bo) {
        if (!researchProperties.getAgent().isEnabled()) {
            throw new ServiceException("TradingAgents 深度研究未启用（quantpf.research.agent.enabled=false），请先启用或改用普通研究任务");
        }
        AgentResearchMode mode = parseMode(bo.getResearchMode());
        // 研究模式 → 任务类型路由：RISK_DEBATE → 风险辩论；DEBATE/DEEP_RESEARCH/EXPLAIN → 多智能体辩论（v1）
        String taskType = mode == AgentResearchMode.RISK_DEBATE
            ? ResearchTaskType.RISK_DEBATE.name()
            : ResearchTaskType.TRADING_AGENTS_DEBATE.name();
        ResearchTaskBo taskBo = new ResearchTaskBo();
        taskBo.setTaskType(taskType);
        taskBo.setMaterialIds(bo.getMaterialIds());
        taskBo.setSubjectRefs(bo.getSubjectRefs());
        taskBo.setResearchQuestion(bo.getResearchQuestion());
        taskBo.setResearchPeriod(bo.getResearchPeriod());
        taskBo.setNotifyChannels(bo.getNotifyChannels());
        taskBo.setIdempotencyKey(bo.getIdempotencyKey());
        Long taskId = taskService.createTask(taskBo, true);
        log.info("多智能体深度分析任务已提交：taskId={}，researchMode={}，taskType={}", taskId, mode.name(), taskType);
        return taskId;
    }

    /**
     * 分页查询智能体运行记录（智能体分析页历史任务列表）。
     *
     * @param status       运行状态筛选（可空）
     * @param researchMode 研究模式筛选（可空）
     * @param pageQuery    分页参数
     */
    public PageResult<AgentRunVo> pageAgentRuns(String status, String researchMode, PageQuery pageQuery) {
        LambdaQueryWrapper<AgentRun> wrapper = new LambdaQueryWrapper<AgentRun>()
            .eq(StrUtil.isNotBlank(status), AgentRun::getStatus, status)
            .eq(StrUtil.isNotBlank(researchMode), AgentRun::getResearchMode, researchMode)
            .orderByDesc(AgentRun::getCreateTime);
        Page<AgentRunVo> page = agentRunMapper.selectVoPage(pageQuery.build(), wrapper);
        List<AgentRunVo> rows = page.getRecords();
        if (rows != null) {
            rows.forEach(this::fillTexts);
        }
        return PageResult.build(rows, page.getTotal());
    }

    /**
     * 智能体运行详情聚合（run + 辩论记录 + 任务信息 + 通知记录一次返回，详设文档 §2.1.3 防串行请求）。
     *
     * @param pkId AgentRun 主键
     * @return 详情聚合 Vo；不存在返回 null
     */
    public AgentRunDetailVo getAgentRunDetail(Long pkId) {
        AgentRunVo run = agentRunMapper.selectVoById(pkId);
        if (run == null) {
            return null;
        }
        fillTexts(run);
        AgentRunDetailVo detail = new AgentRunDetailVo();
        detail.setRun(run);
        // 辩论记录：按轮次 + 同轮顺序排列（原文保真）
        List<AgentDebateMessageVo> messages = messageMapper.selectVoList(
            new LambdaQueryWrapper<AgentDebateMessage>()
                .eq(AgentDebateMessage::getAgentRunPk, pkId)
                .orderByAsc(AgentDebateMessage::getRoundNo)
                .orderByAsc(AgentDebateMessage::getCreatedOrder));
        if (messages != null) {
            messages.forEach(message -> {
                message.setRoleCodeText(AgentRoleCode.descOf(message.getRoleCode()));
                message.setStanceText(AgentStance.descOf(message.getStance()));
            });
        }
        detail.setMessages(messages);
        // 任务信息（单次查询回填）
        if (run.getResearchTaskId() != null) {
            ResearchTask task = taskMapper.selectById(run.getResearchTaskId());
            if (task != null) {
                detail.setTaskCode(task.getTaskCode());
                detail.setTaskStatus(task.getStatus());
                detail.setTaskStatusText(ResearchTaskStatus.descOf(task.getStatus()));
            }
            // 通知记录：按任务维度（bizId=taskId）批量取回
            List<ResearchNotifyRecordVo> notifyRecords = notifyRecordMapper.selectVoList(
                new LambdaQueryWrapper<ResearchNotifyRecord>()
                    .eq(ResearchNotifyRecord::getBizId, run.getResearchTaskId())
                    .orderByDesc(ResearchNotifyRecord::getCreateTime));
            if (notifyRecords != null) {
                notifyRecords.forEach(record -> {
                    record.setBizTypeText(NotifyBizType.descOf(record.getBizType()));
                    record.setChannelText(NotifyChannel.descOf(record.getChannel()));
                    record.setSendStatusText(NotifySendStatus.descOf(record.getSendStatus()));
                });
            }
            detail.setNotifyRecords(notifyRecords);
        }
        return detail;
    }

    /**
     * 取消智能体运行（未终结的 QUEUED/RUNNING 可取消；联动取消研究任务）。
     *
     * @param pkId   AgentRun 主键
     * @param reason 取消原因（可空）
     */
    @Transactional(rollbackFor = Exception.class)
    public void cancel(Long pkId, String reason) {
        AgentRun run = agentRunMapper.selectById(pkId);
        if (run == null) {
            throw new ServiceException("智能体运行记录不存在（QPF-AGENT-004）");
        }
        String status = run.getStatus();
        if (!AgentRunStatus.QUEUED.name().equals(status) && !AgentRunStatus.RUNNING.name().equals(status)) {
            throw new ServiceException(StrUtil.format(
                "智能体运行已终结（当前状态 {}），不允许取消（QPF-RESEARCH-003）", AgentRunStatus.descOf(status)));
        }
        agentRunMapper.update(null, new LambdaUpdateWrapper<AgentRun>()
            .eq(AgentRun::getPkId, pkId)
            .eq(AgentRun::getStatus, status)
            .set(AgentRun::getStatus, AgentRunStatus.CANCELLED.name())
            .set(AgentRun::getFinishedAt, LocalDateTime.now())
            .set(AgentRun::getRemark, JsonSafe.truncate(reason, 500))
            .set(AgentRun::getUpdateBy, AuditUsers.currentUserOrNull()));
        log.info("智能体运行已取消：agentRunId={}，pkId={}，原状态={}，reason={}", run.getAgentRunId(), pkId, status, reason);
        // 联动取消研究任务（任务已终态时忽略——取消是幂等旁路操作）
        if (run.getResearchTaskId() != null) {
            try {
                taskService.cancelTask(run.getResearchTaskId(), StrUtil.blankToDefault(reason, "用户取消智能体分析"));
            } catch (ServiceException e) {
                log.warn("联动取消研究任务未生效（任务可能已终态）：taskId={}，err={}", run.getResearchTaskId(), e.getMessage());
            }
        }
    }

    private AgentResearchMode parseMode(String raw) {
        if (StrUtil.isBlank(raw)) {
            throw new ServiceException("研究模式不能为空（须为 DEBATE/RISK_DEBATE/DEEP_RESEARCH/EXPLAIN）");
        }
        for (AgentResearchMode mode : AgentResearchMode.values()) {
            if (mode.name().equalsIgnoreCase(raw.trim())) {
                return mode;
            }
        }
        throw new ServiceException(StrUtil.format("研究模式 [{}] 非法（须为 DEBATE/RISK_DEBATE/DEEP_RESEARCH/EXPLAIN）", raw));
    }

    private void fillTexts(AgentRunVo vo) {
        vo.setResearchModeText(AgentResearchMode.descOf(vo.getResearchMode()));
        vo.setStatusText(AgentRunStatus.descOf(vo.getStatus()));
    }
}
