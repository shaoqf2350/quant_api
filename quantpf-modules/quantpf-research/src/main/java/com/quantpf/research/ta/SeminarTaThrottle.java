package com.quantpf.research.ta;

import org.dromara.common.core.exception.ServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 派发节流（详设 §6.10）。
 *
 * <p>计数<b>在数据库内完成</b>，不使用 JVM 内存计数：多实例/多 worker 并发时
 * 仍以 {@code ta_batch} 的非终态行数为唯一口径。</p>
 *
 * <p>阈值默认 10、上限 11（TA 实际容量 1 RUNNING + 10 QUEUED = 11），
 * 配置越界由 {@link TaWorkflowProperties} 的 {@code @Max} 在启动期拦下。</p>
 *
 * <p>被节流时<b>不写 outbox、不调 Dify、也不建 ta_batch</b>：若先建批次再拒绝，
 * 该批次本身会成为非终态并持续占用名额，形成自锁。</p>
 */
@Service
public class SeminarTaThrottle {

    private static final Logger LOG = LoggerFactory.getLogger(SeminarTaThrottle.class);

    /** 非终态口径：PENDING/SUBMITTED/ACCEPTED/RUNNING（详设 §6.10）。 */
    /** 额度计数口径：只算“真正在 TA 手上”的批次，见 {@link #COUNT_SQL}。 */
    static final String COUNT_SQL = """
        SELECT COUNT(*) FROM quantpf_research_seminar_ta_batch b
        WHERE b.status IN ('SUBMITTED','ACCEPTED','RUNNING')
           OR EXISTS (SELECT 1 FROM quantpf_research_integration_outbox o
                      WHERE o.ta_batch_id=b.pk_id AND o.event_type='SEMINAR_TA_SUBMIT'
                        AND o.status IN ('PENDING','PROCESSING','RETRY','SENT'))
        """;

    private final JdbcTemplate jdbc;
    private final TaWorkflowProperties properties;

    public SeminarTaThrottle(JdbcTemplate jdbc, TaWorkflowProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    /** 当前非终态批次数。 */
    public int nonTerminalCount() {
        Integer count = jdbc.queryForObject(COUNT_SQL, Integer.class);
        return count == null ? 0 : count;
    }

    /** 当前生效阈值。 */
    public int limit() {
        return properties.getThrottle().getMaxNonTerminal();
    }

    /**
     * 校验是否还有派发余量。
     *
     * @throws ServiceException 非终态数达到阈值，HTTP 语义 503（可重试）
     */
    public void requireCapacity() {
        int count = nonTerminalCount();
        int limit = limit();
        if (count >= limit) {
            LOG.warn("TA 派发节流触发：blocked={} nonTerminalCount={} limit={}", true, count, limit);
            throw new ServiceException("等待 TA 容量：当前非终态 TA 批次已达上限 " + limit, 503);
        }
    }
}