package com.quantpf.research.dify;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.common.dify.DifyApiException;
import com.quantpf.common.dify.DifyAppResolver;
import com.quantpf.common.dify.DifyProperties;
import com.quantpf.common.dify.DifySecretResolver;
import com.quantpf.domain.entity.QuantpfDifyApp;
import com.quantpf.domain.persistence.mapper.QuantpfDifyAppMapper;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.redis.utils.RedisUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dify 应用解析器默认实现（表优先 → env 兜底 → fail-closed）。
 *
 * <p>缓存：Redis Hash {@code quantpf:dify:apps:v1}，field=appCode，value=「地址|模式|超时|引用」。
 * 缓存里**只放引用，不放密钥明文**；TTL 到次日 00:05，保存/删除/启停即 delete。
 * Redis 不可用时降级直查库，只记 WARN。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
public class DifyAppResolverImpl implements DifyAppResolver {

    /** 缓存键（设计 §4.4）。 */
    public static final String CACHE_KEY = "quantpf:dify:apps:v1";

    private final QuantpfDifyAppMapper mapper;
    private final DifyProperties properties;
    private final DifySecretResolver secretResolver = new DifySecretResolver();

    public DifyAppResolverImpl(QuantpfDifyAppMapper mapper, DifyProperties properties) {
        this.mapper = mapper;
        this.properties = properties;
    }

    @Override
    public Resolved resolve(String appCode) {
        if (appCode == null || appCode.isBlank()) {
            throw new DifyApiException("应用编码为空（APP_NOT_CONFIGURED）");
        }
        String cached = readCache(appCode);
        if (cached != null) {
            return fromCached(appCode, cached);
        }
        QuantpfDifyApp row = queryOne(appCode);
        if (row != null) {
            writeCache(appCode, encode(row));
            return fromRow(appCode, row);
        }
        Resolved fallback = fromProperties(appCode);
        if (fallback != null) {
            return fallback;
        }
        log.warn("Dify 应用未配置：appCode={}", appCode);
        throw new DifyApiException("APP_NOT_CONFIGURED: " + appCode);
    }

    @Override
    public void evictAll() {
        try {
            RedisUtils.deleteObject(CACHE_KEY);
            log.info("Dify 应用缓存已清空：key={}", CACHE_KEY);
        } catch (RuntimeException ex) {
            log.warn("清空 Dify 应用缓存失败（降级直查库）：{}", ex.getClass().getSimpleName());
        }
    }

    /** 每日 00:05 全量重建（与设计 §4.4 一致）。 */
    @Scheduled(cron = "0 5 0 * * ?")
    public void rebuildCache() {
        evictAll();
        List<QuantpfDifyApp> rows = mapper.selectList(new LambdaQueryWrapper<QuantpfDifyApp>()
            .eq(QuantpfDifyApp::getDelFlag, "0").eq(QuantpfDifyApp::getEnabled, "Y"));
        Map<String, String> map = new LinkedHashMap<>();
        for (QuantpfDifyApp row : rows) {
            map.put(row.getAppCode(), encode(row));
        }
        if (map.isEmpty()) {
            return;
        }
        try {
            RedisUtils.setCacheMap(CACHE_KEY, map);
            RedisUtils.expire(CACHE_KEY, ttlUntilNext());
            log.info("Dify 应用缓存重建完成：rows={}", map.size());
        } catch (RuntimeException ex) {
            log.warn("Dify 应用缓存重建失败（不影响解析）：{}", ex.getClass().getSimpleName());
        }
    }

    private QuantpfDifyApp queryOne(String appCode) {
        try {
            return mapper.selectOne(new LambdaQueryWrapper<QuantpfDifyApp>()
                .eq(QuantpfDifyApp::getAppCode, appCode)
                .eq(QuantpfDifyApp::getDelFlag, "0")
                .eq(QuantpfDifyApp::getEnabled, "Y")
                .last("limit 1"));
        } catch (RuntimeException ex) {
            log.warn("查询 Dify 应用配置失败：appCode={}，error={}", appCode, ex.getClass().getSimpleName());
            return null;
        }
    }

    private String readCache(String appCode) {
        try {
            Map<String, String> map = RedisUtils.getCacheMap(CACHE_KEY);
            return map == null ? null : map.get(appCode);
        } catch (RuntimeException ex) {
            log.warn("读 Dify 应用缓存失败（降级直查库）：{}", ex.getClass().getSimpleName());
            return null;
        }
    }

    private void writeCache(String appCode, String value) {
        try {
            Map<String, String> map = RedisUtils.getCacheMap(CACHE_KEY);
            Map<String, String> next = map == null ? new LinkedHashMap<>() : new LinkedHashMap<>(map);
            next.put(appCode, value);
            RedisUtils.setCacheMap(CACHE_KEY, next);
            RedisUtils.expire(CACHE_KEY, ttlUntilNext());
        } catch (RuntimeException ex) {
            log.warn("写 Dify 应用缓存失败（忽略）：{}", ex.getClass().getSimpleName());
        }
    }

    private static String encode(QuantpfDifyApp row) {
        return String.join("|", nullSafe(row.getBaseUrl()), nullSafe(row.getAppMode()),
            String.valueOf(row.getTimeoutMs() == null ? 30000 : row.getTimeoutMs()), nullSafe(row.getApiKeyRef()));
    }

    private Resolved fromCached(String appCode, String value) {
        String[] parts = value.split("\\|", -1);
        if (parts.length < 4) {
            evictAll();
            throw new DifyApiException("APP_NOT_CONFIGURED: " + appCode);
        }
        String apiKey = secretResolver.resolve(parts[3]);
        return new Resolved(appCode, parts[0], apiKey, parts[1], parseInt(parts[2]), true);
    }

    private Resolved fromRow(String appCode, QuantpfDifyApp row) {
        return new Resolved(appCode, row.getBaseUrl(), secretResolver.resolve(row.getApiKeyRef()),
            row.getAppMode(), row.getTimeoutMs() == null ? 30000 : row.getTimeoutMs(), true);
    }

    private Resolved fromProperties(String appCode) {
        if (properties == null || properties.getApps() == null) {
            return null;
        }
        DifyProperties.App app = properties.getApps().get(appCode);
        if (app == null || app.getApiKey() == null || app.getApiKey().isBlank()) {
            return null;
        }
        return new Resolved(appCode, properties.getBaseUrl(), app.getApiKey().strip(), appCode,
            (int) properties.getReadTimeout().toMillis(), false);
    }

    private static Duration ttlUntilNext() {
        LocalDateTime next = LocalDate.now().plusDays(1).atTime(0, 5);
        Duration d = Duration.between(LocalDateTime.now(), next);
        return d.isNegative() ? Duration.ofMinutes(5) : d;
    }

    private static int parseInt(String v) {
        try {
            return Integer.parseInt(v.trim());
        } catch (RuntimeException ex) {
            return 30000;
        }
    }

    private static String nullSafe(String v) {
        return v == null ? "" : v;
    }
}
