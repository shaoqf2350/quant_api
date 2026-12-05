package com.quantpf.research.brief;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.ResearchNewsBrief;
import com.quantpf.domain.persistence.mapper.ResearchNewsBriefMapper;
import com.quantpf.research.config.ResearchProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.redis.utils.RedisUtils;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 速递新闻编码发号器（《详设_2 落地指导》§1.5-⑰ news_code 发号规则 / §1.7 brief:seq 键）。
 *
 * <p>19 位编码 = {@code yyyyMMddHH}（收录时刻，10 位）+ 当日 9 位零填充序号。序号由 Redis
 * {@code INCR {codeSeqKeyPrefix}:{yyyyMMdd}}（TTL 48h）发放；Redis 异常降级为 synchronized 块内
 * 查 DB 当日 MAX(news_code) 后缀 +1（selectOne orderByDesc limit 1，判空从 1 起）；
 * 唯一键 uk_news_code 兜底（冲突重试由调用方执行）。编码仅承载「收录时刻 + 顺序」，不承载业务语义。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NewsCodeGenerator {

    /** 收录时刻前缀（10 位：yyyyMMddHH） */
    private static final DateTimeFormatter HOUR_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHH");
    /** 当日键（8 位：yyyyMMdd） */
    private static final DateTimeFormatter DAY_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd");
    /** 序号位数（9 位零填充） */
    private static final int SEQ_WIDTH = 9;
    /** Redis 序号键 TTL（48h，跨日自然过期） */
    private static final Duration SEQ_KEY_TTL = Duration.ofHours(48);

    private final ResearchProperties researchProperties;
    private final ResearchNewsBriefMapper briefMapper;

    /**
     * 发放下一个新闻编码。
     *
     * @param collectedAt 收录时刻（null 回落当前时间）
     * @return 19 位新闻编码（yyyyMMddHH + 9 位当日序号）
     */
    public String next(LocalDateTime collectedAt) {
        LocalDateTime time = collectedAt == null ? LocalDateTime.now() : collectedAt;
        String day = time.format(DAY_FORMAT);
        long seq;
        try {
            seq = nextFromRedis(day);
        } catch (Exception e) {
            log.warn("Redis 发号不可用，降级 DB 锁内取号，day={}，原因={}", day, e.getMessage());
            seq = nextFromDbSynchronized(day);
        }
        String code = time.format(HOUR_FORMAT) + pad(seq);
        log.debug("速递编码发放，day={}，seq={}，newsCode={}", day, seq, code);
        return code;
    }

    /**
     * Redis 发号：INCR {prefix}:{yyyyMMdd}，首次创建后设置 48h TTL。
     */
    private long nextFromRedis(String day) {
        String prefix = researchProperties.getBrief() == null
            ? null : researchProperties.getBrief().getCodeSeqKeyPrefix();
        String key = StrUtil.blankToDefault(prefix, "quant:research:brief:seq") + ":" + day;
        long seq = RedisUtils.incrAtomicValue(key);
        if (seq <= 1L) {
            // 首次发号（或键过期重建）：设置 TTL；失败不影响本次发号
            try {
                RedisUtils.expire(key, SEQ_KEY_TTL);
            } catch (Exception e) {
                log.warn("速递序号键 TTL 设置失败（不影响发号），key={}", key, e);
            }
        }
        return seq;
    }

    /**
     * DB 降级发号：synchronized 块内查当日 MAX(news_code) 后缀 +1（判空从 1 起）。
     * 并发多实例场景由 uk_news_code 唯一键兜底（调用方冲突重试）。
     */
    private synchronized long nextFromDbSynchronized(String day) {
        ResearchNewsBrief latest = briefMapper.selectOne(new LambdaQueryWrapper<ResearchNewsBrief>()
            .likeRight(ResearchNewsBrief::getNewsCode, day)
            .orderByDesc(ResearchNewsBrief::getNewsCode)
            .last("LIMIT 1"));
        if (latest == null || StrUtil.isBlank(latest.getNewsCode())
            || latest.getNewsCode().length() < 10 + SEQ_WIDTH) {
            return 1L;
        }
        String suffix = latest.getNewsCode().substring(10);
        try {
            return Long.parseLong(suffix) + 1;
        } catch (NumberFormatException e) {
            log.warn("当日最大编码后缀非法（{}），按 1 起号", suffix);
            return 1L;
        }
    }

    /**
     * 9 位零填充（超宽不截断，交由唯一键/列宽校验暴露异常）。
     */
    private String pad(long seq) {
        return String.format("%0" + SEQ_WIDTH + "d", seq);
    }
}
