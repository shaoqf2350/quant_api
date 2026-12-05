package com.quantpf.research.task;

import cn.hutool.core.util.StrUtil;
import com.quantpf.research.config.ResearchProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.redis.utils.RedisUtils;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RStream;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.api.stream.StreamCreateGroupArgs;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamReadGroupArgs;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 研究任务 Redis Stream 队列（《详设_2 代码落地指导文档》§1.7 queue:task）。
 *
 * <p>结构：Stream {@code quant:research:queue:task}（消费者组 quantpf-research，XADD 任务ID）
 * + 延迟重试 ZSET {@code quant:research:queue:task:retry}（score=触发时间戳，TaskTimeoutCompensator 扫描）。
 * 消费模型：独立守护线程循环 XREADGROUP → 处理 → XACK；处理异常也 ACK
 * （任务状态机 + 超时补偿器兜底恢复，避免毒消息无限重投）。</p>
 *
 * <p>降级原则：Redis 异常时<strong>降级为直接异步执行并 log.warn，不许抛到用户</strong>；
 * 缓存/队列一律非权威，任务状态以 MySQL 为准（详设文档 §1.7 原则）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResearchTaskQueue {

    /** 延迟重试 ZSET 键（详设文档 §1.7：queue:task:retry，score=触发时间戳） */
    private static final String RETRY_ZSET_KEY = "quant:research:queue:task:retry";

    /** Stream 消息字段名 */
    private static final String FIELD_TASK_ID = "taskId";

    /** XREADGROUP 阻塞超时（短阻塞，便于停机快速退出） */
    private static final Duration READ_BLOCK = Duration.ofSeconds(2);

    /** 单批消费条数 */
    private static final int BATCH_COUNT = 16;

    /** Redis 异常时的消费退避（毫秒） */
    private static final long ERROR_BACKOFF_MS = 5000L;

    private final ResearchProperties researchProperties;
    /** 执行器懒解析：队列消费线程运行期才取 Bean，规避 queue ↔ executor 构造期循环依赖 */
    private final ObjectProvider<ResearchTaskExecutor> executorProvider;

    private volatile boolean running;
    private Thread consumerThread;
    private String consumerName;

    /**
     * 启动：确保消费者组存在（幂等）+ 拉起消费线程。
     */
    @PostConstruct
    public void start() {
        consumerName = "consumer-" + UUID.randomUUID().toString().substring(0, 8);
        ensureConsumerGroup();
        running = true;
        consumerThread = new Thread(this::consumeLoop, "quantpf-research-queue");
        consumerThread.setDaemon(true);
        consumerThread.start();
        log.info("研究任务队列消费线程已启动：stream={}，group={}，consumer={}",
            streamKey(), consumerGroup(), consumerName);
    }

    /**
     * 停机：置停止标记并中断阻塞读。
     */
    @PreDestroy
    public void stop() {
        running = false;
        if (consumerThread != null) {
            consumerThread.interrupt();
        }
        log.info("研究任务队列消费线程已停止");
    }

    /**
     * 入队（XADD 任务ID）。
     *
     * @param taskId 研究任务主键
     * @return true=入队成功；false=Redis 异常已降级为直接异步执行
     */
    public boolean enqueue(Long taskId) {
        if (taskId == null) {
            return false;
        }
        try {
            RStream<String, String> stream = RedisUtils.getClient().getStream(streamKey());
            StreamMessageId id = stream.add(StreamAddArgs.entry(FIELD_TASK_ID, String.valueOf(taskId)));
            log.info("研究任务已入队：taskId={}，messageId={}", taskId, id);
            return true;
        } catch (Exception e) {
            // 降级：Redis 异常不许抛到用户，改为直接异步执行（DB 状态仍是权威）
            log.warn("研究任务入队失败（Redis 异常），降级为直接异步执行：taskId={}，err={}", taskId, e.getMessage());
            try {
                executorProvider.getObject().executeAsync(taskId);
            } catch (Exception ex) {
                log.error("研究任务降级异步执行也失败，等待超时补偿器扫表恢复：taskId={}", taskId, ex);
            }
            return false;
        }
    }

    /**
     * 延迟入队（写重试 ZSET，score=触发时间戳；到期由 TaskTimeoutCompensator 转入 Stream）。
     *
     * @param taskId       研究任务主键
     * @param delaySeconds 延迟秒数（指数退避由调用方计算）
     */
    public void enqueueWithDelay(Long taskId, long delaySeconds) {
        if (taskId == null) {
            return;
        }
        long dueAt = System.currentTimeMillis() + Math.max(delaySeconds, 0) * 1000L;
        try {
            RScoredSortedSet<String> zset = RedisUtils.getClient().getScoredSortedSet(RETRY_ZSET_KEY);
            zset.add(dueAt, String.valueOf(taskId));
            log.info("研究任务已加入延迟重试队列：taskId={}，delaySeconds={}，dueAt={}", taskId, delaySeconds, dueAt);
        } catch (Exception e) {
            // 降级：ZSET 写失败直接尝试立即入队（入队内部还有直接异步执行兜底）
            log.warn("延迟重试入队失败（Redis 异常），降级为立即入队：taskId={}，err={}", taskId, e.getMessage());
            enqueue(taskId);
        }
    }

    /**
     * 取出到期的延迟重试任务（score ≤ now），并原子移出 ZSET。
     *
     * @return 到期任务ID字符串列表（Redis 异常返回空列表，永不 null）
     */
    public List<String> pollDueRetries() {
        List<String> due = new ArrayList<>();
        try {
            RScoredSortedSet<String> zset = RedisUtils.getClient().getScoredSortedSet(RETRY_ZSET_KEY);
            Collection<String> values = zset.valueRange(0D, true, (double) System.currentTimeMillis(), true);
            if (values == null || values.isEmpty()) {
                return due;
            }
            for (String value : values) {
                if (StrUtil.isBlank(value)) {
                    continue;
                }
                // 先移除后返回：移除失败说明已被其他实例消费，跳过防重复
                if (zset.remove(value)) {
                    due.add(value);
                }
            }
        } catch (Exception e) {
            log.warn("扫描延迟重试队列失败（Redis 异常，等待下轮补偿）：{}", e.getMessage());
        }
        return due;
    }

    /**
     * 确保消费者组存在（MKSTREAM 语义；组已存在 BUSYGROUP 幂等忽略）。
     */
    private void ensureConsumerGroup() {
        try {
            RStream<String, String> stream = RedisUtils.getClient().getStream(streamKey());
            stream.createGroup(StreamCreateGroupArgs.name(consumerGroup()).makeStream().id(StreamMessageId.ALL));
            log.info("研究任务队列消费者组已创建：stream={}，group={}", streamKey(), consumerGroup());
        } catch (Exception e) {
            String msg = StrUtil.blankToDefault(e.getMessage(), "");
            if (msg.contains("BUSYGROUP")) {
                log.debug("研究任务队列消费者组已存在，跳过创建：group={}", consumerGroup());
            } else {
                // Redis 暂不可用不阻断启动：消费线程内自带退避重试，恢复后自动接管
                log.warn("研究任务队列消费者组创建失败（Redis 异常，消费线程将持续重试）：{}", msg);
            }
        }
    }

    /**
     * 消费主循环：XREADGROUP → 执行 → XACK；Redis 异常退避 5s 重试。
     */
    private void consumeLoop() {
        while (running) {
            try {
                RStream<String, String> stream = RedisUtils.getClient().getStream(streamKey());
                Map<StreamMessageId, Map<String, String>> batch = stream.readGroup(
                    consumerGroup(), consumerName,
                    StreamReadGroupArgs.neverDelivered().count(BATCH_COUNT).timeout(READ_BLOCK));
                if (batch == null || batch.isEmpty()) {
                    continue;
                }
                for (Map.Entry<StreamMessageId, Map<String, String>> entry : batch.entrySet()) {
                    processMessage(entry);
                }
            } catch (Exception e) {
                if (e.getMessage() != null && e.getMessage().contains("NOGROUP")) {
                    ensureConsumerGroup();
                }
                if (!running || Thread.currentThread().isInterrupted()) {
                    break;
                }
                log.warn("研究任务队列消费异常（{}ms 后退避重试）：{}", ERROR_BACKOFF_MS, e.getMessage());
                try {
                    Thread.sleep(ERROR_BACKOFF_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    /**
     * 处理单条消息：解析 taskId → 执行 → ACK（执行异常也 ACK，状态机+补偿器兜底，防毒消息循环）。
     */
    private void processMessage(Map.Entry<StreamMessageId, Map<String, String>> entry) {
        StreamMessageId messageId = entry.getKey();
        String rawTaskId = entry.getValue() == null ? null : entry.getValue().get(FIELD_TASK_ID);
        Long taskId = null;
        try {
            if (StrUtil.isNotBlank(rawTaskId)) {
                taskId = Long.valueOf(rawTaskId.trim());
            }
            if (taskId == null) {
                log.warn("队列消息缺少有效 taskId，丢弃：messageId={}，payload={}", messageId, entry.getValue());
            } else {
                executorProvider.getObject().execute(taskId);
            }
        } catch (Exception e) {
            log.error("队列消息处理异常（ACK 后由状态机/补偿器恢复）：messageId={}，taskId={}", messageId, taskId, e);
        } finally {
            ack(messageId);
        }
    }

    private void ack(StreamMessageId messageId) {
        try {
            RedisUtils.getClient().getStream(streamKey()).ack(consumerGroup(), messageId);
        } catch (Exception e) {
            log.warn("队列消息 ACK 失败（消息将进入 PEL，由补偿链兜底）：messageId={}，err={}", messageId, e.getMessage());
        }
    }

    private String streamKey() {
        return researchProperties.getQueue().getStreamKey();
    }

    private String consumerGroup() {
        return researchProperties.getQueue().getConsumerGroup();
    }
}
