package com.quantpf.research.dify;

import com.quantpf.research.support.AuditUsers;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.redis.utils.RedisUtils;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 任务运行进度缓存（《详设_2 代码落地指导文档》§1.7 run:progress:{taskId}）。
 *
 * <p>Redis Hash：status / currentStep / percent / stepName，TTL 1 小时；
 * 供前端任务详情时间线 SSE 实时刷新。<strong>缓存非权威、可丢失重建，终态一律以 DB 为准</strong>；
 * Redis 异常静默降级（log.debug），绝不影响主执行链路。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
public class DifyProgressCache {

    /** 进度缓存键前缀（详设文档 §1.7：quant:research:run:progress:{taskId}） */
    private static final String KEY_PREFIX = "quant:research:run:progress:";

    /** 缓存 TTL（1 小时） */
    private static final Duration TTL = Duration.ofHours(1);

    /**
     * 刷新任务进度（全量覆盖四个字段）。
     *
     * @param taskId      研究任务ID
     * @param status      任务状态（ResearchTaskStatus 枚举名）
     * @param currentStep 当前步骤编码
     * @param percent     进度百分比（0~100，可为 null）
     * @param stepName    当前步骤普通语言名称
     */
    public void update(Long taskId, String status, String currentStep, Integer percent, String stepName) {
        if (taskId == null) {
            return;
        }
        try {
            Map<String, String> progress = new LinkedHashMap<>(4);
            progress.put("status", nullToEmpty(status));
            progress.put("currentStep", nullToEmpty(currentStep));
            progress.put("percent", percent == null ? "" : String.valueOf(percent));
            progress.put("stepName", nullToEmpty(stepName));
            progress.put("updatedAt", String.valueOf(System.currentTimeMillis()));
            progress.put("updatedBy", String.valueOf(AuditUsers.currentUserOrNull()));
            RedisUtils.setCacheMap(key(taskId), progress);
            RedisUtils.expire(key(taskId), TTL);
        } catch (Exception e) {
            // 进度缓存只加速展示，Redis 异常静默降级（详设文档 §1.7 原则）
            log.debug("刷新任务进度缓存失败（降级忽略），taskId={}：{}", taskId, e.getMessage());
        }
    }

    /**
     * 读取任务进度（供时间线/详情接口合并展示）。
     *
     * @param taskId 研究任务ID
     * @return 进度 Map；不存在或 Redis 异常时返回空 Map（永不返回 null）
     */
    public Map<String, Object> getProgress(Long taskId) {
        if (taskId == null) {
            return Map.of();
        }
        try {
            Map<String, Object> cached = RedisUtils.getCacheMap(key(taskId));
            return cached == null ? Map.of() : cached;
        } catch (Exception e) {
            log.debug("读取任务进度缓存失败（降级忽略），taskId={}：{}", taskId, e.getMessage());
            return Map.of();
        }
    }

    private String key(Long taskId) {
        return KEY_PREFIX + taskId;
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
