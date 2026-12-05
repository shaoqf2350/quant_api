package com.quantpf.research.task;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.quantpf.domain.entity.DifyInvocation;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.entity.ResearchTaskRun;
import com.quantpf.domain.enums.InvocationStatus;
import com.quantpf.domain.enums.ResearchTaskStatus;
import com.quantpf.domain.enums.TaskRunStatus;
import com.quantpf.domain.event.ResearchTaskCompletedEvent;
import com.quantpf.domain.persistence.mapper.DifyInvocationMapper;
import com.quantpf.domain.persistence.mapper.ResearchTaskMapper;
import com.quantpf.domain.persistence.mapper.ResearchTaskRunMapper;
import com.quantpf.research.config.ResearchProperties;
import com.quantpf.research.dify.DifyInvocationRecorder;
import com.quantpf.research.dify.DifyProgressCache;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 任务超时/重试补偿器（《详设_2 代码落地指导文档》§1.7 任务队列补偿、§2.2 TaskTimeoutCompensator）。
 *
 * <p>两条扫描链（Redis 宕机时 DB 为权威兜底，详设文档 §1.7 降级矩阵）：</p>
 * <ol>
 *     <li>RUNNING 超时扫描（每分钟）：started_at + timeout_seconds（缺省 180s）已过 →
 *     RETRYABLE（retry_count &lt; max_retry，延迟重入队）或 FAILED（超限），并终态化 invocation/task_run；</li>
 *     <li>RETRYABLE 重入队扫描（队列配置 cron）：先消费延迟重试 ZSET 到期项；再 DB 兜底扫描
 *     "置 RETRYABLE 后长时间未入队"的任务（Redis 重启/消息丢失场景），CAS 迁移 RETRYABLE→QUEUED 后重新入队。</li>
 * </ol>
 *
 * <p>全部迁移经状态机转移表校验 + CAS 条件更新（与执行器/其他实例并发安全）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskTimeoutCompensator {

    /** 超时错误码（详设文档 附录B：QPF-DIFY-002 调用超时） */
    private static final String TIMEOUT_CODE = "QPF-DIFY-002";

    /** DB 兜底扫描的滞留阈值倍数（置 RETRYABLE 后超过 3×退避仍未入队视为丢失） */
    private static final int STALE_MULTIPLIER = 3;

    private final ResearchTaskMapper taskMapper;
    private final ResearchTaskRunMapper runMapper;
    private final DifyInvocationMapper invocationMapper;
    private final DifyInvocationRecorder invocationRecorder;
    private final DifyProgressCache progressCache;
    private final ResearchTaskQueue taskQueue;
    private final ResearchProperties researchProperties;
    private final ApplicationEventPublisher eventPublisher;
    private final com.quantpf.research.seminar.SeminarExecutionOwnership seminarOwnership;

    /**
     * 扫描 RUNNING 超时任务（每分钟）：超时 → RETRYABLE（未超限，延迟重入队）或 FAILED。
     */
    @Scheduled(initialDelay = 30_000L, fixedDelay = 60_000L)
    public void scanTimedOutRunning() {
        try {
            List<ResearchTask> runningTasks = taskMapper.selectList(new LambdaQueryWrapper<ResearchTask>()
                .eq(ResearchTask::getStatus, ResearchTaskStatus.RUNNING.name())
                .apply(com.quantpf.research.seminar.SeminarExecutionOwnership.NOT_SEMINAR));
            if (runningTasks == null || runningTasks.isEmpty()) {
                return;
            }
            LocalDateTime now = LocalDateTime.now();
            int timeoutCount = 0;
            for (ResearchTask task : runningTasks) {
                if (task == null || task.getPkId() == null) {
                    continue;
                }
                if (isTimedOut(task, now)) {
                    timeoutCount++;
                    handleTimeout(task);
                }
            }
            if (timeoutCount > 0) {
                log.info("超时扫描完成：RUNNING 任务 {} 个，超时 {} 个已处置", runningTasks.size(), timeoutCount);
            }
        } catch (Exception e) {
            // 补偿任务自身异常只留痕，等待下轮
            log.error("RUNNING 超时扫描异常（等待下轮补偿）", e);
        }
    }

    /**
     * 扫描延迟重试 ZSET 到期项 + DB 兜底重入队（cron 由 quantpf.research.queue.dead-letter-scan-cron 配置）。
     */
    @Scheduled(cron = "${quantpf.research.queue.dead-letter-scan-cron:0 */5 * * * ?}")
    public void scanRetryableTasks() {
        try {
            // 1) 延迟重试 ZSET 到期项（指数退避到期的任务）
            List<String> dueTaskIds = taskQueue.pollDueRetries();
            for (String raw : dueTaskIds) {
                Long taskId = JsonSafe.toLong(raw);
                if (taskId != null) {
                    requeueRetryable(taskId);
                }
            }
            // 2) DB 兜底：置 RETRYABLE 后超过 3×退避仍未入队（Redis 重启/消息丢失），直接重入队
            int backoff = Math.max(researchProperties.getQueue().getRetryBackoffSeconds(), 1);
            LocalDateTime staleBefore = LocalDateTime.now().minusSeconds((long) backoff * STALE_MULTIPLIER);
            List<ResearchTask> staleTasks = taskMapper.selectList(new LambdaQueryWrapper<ResearchTask>()
                .eq(ResearchTask::getStatus, ResearchTaskStatus.RETRYABLE.name())
                .apply(com.quantpf.research.seminar.SeminarExecutionOwnership.NOT_SEMINAR)
                .lt(ResearchTask::getUpdateTime, staleBefore));
            if (staleTasks != null) {
                for (ResearchTask task : staleTasks) {
                    if (task != null && task.getPkId() != null) {
                        requeueRetryable(task.getPkId());
                    }
                }
            }
            // DB is authoritative: recover queued work lost with a dead consumer or Redis restart.
            List<ResearchTask> queued = taskMapper.selectList(new LambdaQueryWrapper<ResearchTask>()
                .eq(ResearchTask::getStatus, ResearchTaskStatus.QUEUED.name())
                .apply(com.quantpf.research.seminar.SeminarExecutionOwnership.NOT_SEMINAR)
                .lt(ResearchTask::getQueuedAt, staleBefore)
                .orderByAsc(ResearchTask::getQueuedAt).last("LIMIT 100"));
            for (ResearchTask task : queued) {
                int claimed = taskMapper.update(null, new LambdaUpdateWrapper<ResearchTask>()
                    .eq(ResearchTask::getPkId, task.getPkId())
                    .eq(ResearchTask::getStatus, ResearchTaskStatus.QUEUED.name())
                    .eq(ResearchTask::getQueuedAt, task.getQueuedAt())
                    .set(ResearchTask::getQueuedAt, LocalDateTime.now()));
                if (claimed == 1) { taskQueue.enqueue(task.getPkId()); }
            }
            if (!dueTaskIds.isEmpty() || (staleTasks != null && !staleTasks.isEmpty())) {
                log.info("重试补偿扫描完成：ZSET 到期 {} 个，DB 兜底滞留 {} 个",
                    dueTaskIds.size(), staleTasks == null ? 0 : staleTasks.size());
            }
        } catch (Exception e) {
            log.error("RETRYABLE 补偿扫描异常（等待下轮）", e);
        }
    }

    /**
     * 超时判定：started_at（缺失时 update_time 兜底）+ timeout_seconds（缺省按配置 180s）已过。
     */
    private boolean isTimedOut(ResearchTask task, LocalDateTime now) {
        LocalDateTime started = task.getStartedAt() != null ? task.getStartedAt() : task.getUpdateTime();
        if (started == null) {
            log.debug("RUNNING 任务缺少 started_at/update_time，无法判定超时，跳过：taskId={}", task.getPkId());
            return false;
        }
        int timeoutSeconds = task.getTimeoutSeconds() != null && task.getTimeoutSeconds() > 0
            ? task.getTimeoutSeconds()
            : researchProperties.getDify().getDefaultTaskTimeoutSeconds();
        return started.plusSeconds(timeoutSeconds).isBefore(now);
    }

    /**
     * 超时处置：终态化 invocation/task_run 留痕 → RETRYABLE（延迟重入队）或 FAILED（超限）。
     */
    private void handleTimeout(ResearchTask task) {
        Long taskId = task.getPkId();
        int retryCount = task.getRetryCount() == null ? 0 : task.getRetryCount();
        int maxRetry = task.getMaxRetry() == null ? 0 : task.getMaxRetry();
        log.warn("任务执行超时（timeout_seconds={}）：taskId={}，taskCode={}，startedAt={}，retryCount={}/{}",
            task.getTimeoutSeconds(), taskId, task.getTaskCode(), task.getStartedAt(), retryCount, maxRetry);
        // 终态化未完成的 invocation（TIMEOUT）与 task_run（TIMEOUT）
        terminateOpenInvocation(taskId);
        terminateOpenRun(taskId);

        if (retryCount < maxRetry) {
            if (casTransition(task, ResearchTaskStatus.RUNNING, ResearchTaskStatus.RETRYABLE,
                w -> w.set(ResearchTask::getErrorCode, TIMEOUT_CODE)
                    .set(ResearchTask::getRetryCount, retryCount + 1))) {
                long delay = (long) researchProperties.getQueue().getRetryBackoffSeconds() * (1L << Math.min(retryCount, 4));
                taskQueue.enqueueWithDelay(taskId, delay);
                progressCache.update(taskId, ResearchTaskStatus.RETRYABLE.name(), "TIMEOUT_WAIT_RETRY", 30,
                    StrUtil.format("执行超时，{} 秒后第 {} 次重试", delay, retryCount + 1));
                log.info("超时任务置 RETRYABLE 并延迟重入队：taskId={}，retryCount={}→{}，delaySeconds={}",
                    taskId, retryCount, retryCount + 1, delay);
            }
        } else if (casTransition(task, ResearchTaskStatus.RUNNING, ResearchTaskStatus.FAILED,
            w -> w.set(ResearchTask::getErrorCode, TIMEOUT_CODE)
                .set(ResearchTask::getFinishedAt, LocalDateTime.now()))) {
            progressCache.update(taskId, ResearchTaskStatus.FAILED.name(), "TIMEOUT_FAILED", 100, "执行超时且重试超限，任务失败");
            log.error("超时任务重试超限置 FAILED：taskId={}，taskCode={}，retryCount={}/{}", taskId, task.getTaskCode(), retryCount, maxRetry);
            publishCompleted(task, ResearchTaskStatus.FAILED.name());
        }
    }

    /**
     * RETRYABLE 任务重入队（ZSET 到期项 / DB 兜底共用；CAS 防并发重复入队）。
     */
    private void requeueRetryable(Long taskId) {
        if (seminarOwnership.bound(taskId)) return;
        ResearchTask task = taskMapper.selectById(taskId);
        if (task == null) {
            log.warn("重入队任务不存在，移出重试链：taskId={}", taskId);
            return;
        }
        if (!ResearchTaskStatus.RETRYABLE.name().equals(task.getStatus())) {
            log.debug("任务非 RETRYABLE 状态（当前 {}），跳过重入队：taskId={}", task.getStatus(), taskId);
            return;
        }
        int retryCount = task.getRetryCount() == null ? 0 : task.getRetryCount();
        int maxRetry = task.getMaxRetry() == null ? 0 : task.getMaxRetry();
        if (retryCount > maxRetry) {
            // 兜底：超限仍在 RETRYABLE 的任务收敛为 FAILED（有界重试红线）
            if (casTransition(task, ResearchTaskStatus.RETRYABLE, ResearchTaskStatus.FAILED,
                w -> w.set(ResearchTask::getFinishedAt, LocalDateTime.now()))) {
                progressCache.update(taskId, ResearchTaskStatus.FAILED.name(), "RETRY_EXHAUSTED", 100, "重试超限，任务失败");
                log.error("重试超限任务置 FAILED：taskId={}，retryCount={}/{}", taskId, retryCount, maxRetry);
                publishCompleted(task, ResearchTaskStatus.FAILED.name());
            }
            return;
        }
        if (casTransition(task, ResearchTaskStatus.RETRYABLE, ResearchTaskStatus.QUEUED,
            w -> w.set(ResearchTask::getQueuedAt, LocalDateTime.now()))) {
            taskQueue.enqueue(taskId);
            log.info("RETRYABLE 任务已重入队：taskId={}，taskCode={}，retryCount={}", taskId, task.getTaskCode(), retryCount);
        }
    }

    /**
     * 终态化该任务最近一条未完成的 invocation（INITIATED/STREAMING → TIMEOUT）。
     */
    private void terminateOpenInvocation(Long taskId) {
        try {
            List<DifyInvocation> open = invocationMapper.selectList(new LambdaQueryWrapper<DifyInvocation>()
                .eq(DifyInvocation::getResearchTaskId, taskId)
                .in(DifyInvocation::getStatus, InvocationStatus.INITIATED.name(), InvocationStatus.STREAMING.name())
                .orderByDesc(DifyInvocation::getCreateTime)
                .last("LIMIT 1"));
            if (open != null && !open.isEmpty() && open.get(0) != null) {
                invocationRecorder.markTimeout(open.get(0).getPkId(), "任务整体超时，由补偿器终态化");
            }
        } catch (Exception e) {
            log.error("超时 invocation 终态化失败（不阻断任务处置）：taskId={}", taskId, e);
        }
    }

    /**
     * 终态化该任务未完成的 task_run（QUEUED/RUNNING → TIMEOUT）。
     */
    private void terminateOpenRun(Long taskId) {
        try {
            runMapper.update(null, new LambdaUpdateWrapper<ResearchTaskRun>()
                .eq(ResearchTaskRun::getResearchTaskId, taskId)
                .in(ResearchTaskRun::getStatus, TaskRunStatus.QUEUED.name(), TaskRunStatus.RUNNING.name())
                .set(ResearchTaskRun::getStatus, TaskRunStatus.TIMEOUT.name())
                .set(ResearchTaskRun::getErrorCode, TIMEOUT_CODE)
                .set(ResearchTaskRun::getFinishedAt, LocalDateTime.now())
                .set(ResearchTaskRun::getUpdateBy, AuditUsers.currentUserOrNull()));
        } catch (Exception e) {
            log.error("超时 task_run 终态化失败（不阻断任务处置）：taskId={}", taskId, e);
        }
    }

    /**
     * CAS 状态迁移（转移表校验 + 条件更新；未生效=并发已处理，返回 false 幂等跳过）。
     */
    private boolean casTransition(ResearchTask task, ResearchTaskStatus from, ResearchTaskStatus to,
                                  java.util.function.Consumer<LambdaUpdateWrapper<ResearchTask>> extra) {
        if (!from.canTransitionTo(to)) {
            log.error("补偿器状态非法迁移被转移表拦截（QPF-RESEARCH-003）：taskId={}，{} → {}", task.getPkId(), from, to);
            return false;
        }
        LambdaUpdateWrapper<ResearchTask> wrapper = new LambdaUpdateWrapper<ResearchTask>()
            .eq(ResearchTask::getPkId, task.getPkId())
            .eq(ResearchTask::getStatus, from.name())
            .set(ResearchTask::getStatus, to.name())
            .set(ResearchTask::getUpdateBy, AuditUsers.currentUserOrNull());
        if (extra != null) {
            extra.accept(wrapper);
        }
        int updated = taskMapper.update(null, wrapper);
        if (updated == 0) {
            log.debug("补偿迁移未生效（并发已处理）：taskId={}，{} → {}", task.getPkId(), from, to);
            return false;
        }
        task.setStatus(to.name());
        log.info("补偿器任务状态迁移：taskId={}，{} → {}", task.getPkId(), from, to);
        return true;
    }

    private void publishCompleted(ResearchTask task, String finalStatus) {
        try {
            eventPublisher.publishEvent(new ResearchTaskCompletedEvent(task.getPkId(), task.getTaskCode(), finalStatus));
        } catch (Exception e) {
            log.error("补偿器发布任务完成事件失败（不影响终态）：taskId={}", task.getPkId(), e);
        }
    }
}
