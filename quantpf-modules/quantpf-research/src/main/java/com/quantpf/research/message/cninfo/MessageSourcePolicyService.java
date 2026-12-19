package com.quantpf.research.message.cninfo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 来源用途策略（设计 §3.2 / §5.2）。默认拒绝：无行、关闭、过期一律不放行。
 *
 * <p>四种用途各自独立：FETCH / STORE / DISPLAY / MODEL_RESEARCH。策略由已授权运维写入，
 * 本类只读，不提供修改入口，避免业务代码自我授权。</p>
 */
@Service
public class MessageSourcePolicyService {

    private static final String SELECT = """
        SELECT pk_id,source_id,endpoint_name,fetch_allowed,store_allowed,display_allowed,
               research_allowed,store_days,expires_at,closed,policy_version,evidence_ref,reviewed_by
          FROM quantpf_research_message_source_policy
         WHERE source_id=? AND closed=0
         ORDER BY policy_version DESC, pk_id DESC
         LIMIT 1
        """;

    private final JdbcTemplate jdbc;

    public MessageSourcePolicyService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 读取当前生效策略；无行或已关闭返回空。 */
    public Optional<Policy> active(long sourceId) {
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT, sourceId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> row = rows.get(0);
        Policy policy = new Policy(
            ((Number) row.get("pk_id")).longValue(),
            ((Number) row.get("source_id")).longValue(),
            text(row.get("endpoint_name")),
            flag(row.get("fetch_allowed")),
            flag(row.get("store_allowed")),
            flag(row.get("display_allowed")),
            flag(row.get("research_allowed")),
            row.get("store_days") == null ? 0 : ((Number) row.get("store_days")).intValue(),
            time(row.get("expires_at")),
            text(row.get("policy_version")),
            text(row.get("evidence_ref")),
            row.get("reviewed_by") == null ? null : ((Number) row.get("reviewed_by")).longValue());
        return policy.expired(LocalDateTime.now(ZoneOffset.UTC)) ? Optional.empty() : Optional.of(policy);
    }

    /** FETCH：未获许可不得发出外部请求。 */
    public boolean canFetch(Optional<Policy> policy) {
        return policy.map(Policy::fetchAllowed).orElse(false);
    }

    /** STORE：未获许可不得落库、写快照或缓存正文。 */
    public boolean canStore(Optional<Policy> policy) {
        return policy.map(Policy::storeAllowed).orElse(false);
    }

    /** DISPLAY：未获许可不得进入普通阅读、搜索或计数。 */
    public boolean canDisplay(Optional<Policy> policy) {
        return policy.map(Policy::displayAllowed).orElse(false);
    }

    /** MODEL_RESEARCH：未获许可不得进入 D6–D9 研究取数。 */
    public boolean canResearch(Optional<Policy> policy) {
        return policy.map(Policy::researchAllowed).orElse(false);
    }

    private static boolean flag(Object value) {
        return value instanceof Boolean b ? b : value instanceof Number n && n.intValue() != 0;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static LocalDateTime time(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt;
        }
        throw new IllegalStateException("无法解析策略到期时间：" + value.getClass().getSimpleName());
    }

    /**
     * 策略快照。
     *
     * @param storeDays 留存天数；0 表示不自动到期
     */
    public record Policy(long pkId, long sourceId, String endpointName, boolean fetchAllowed,
                         boolean storeAllowed, boolean displayAllowed, boolean researchAllowed,
                         int storeDays, LocalDateTime expiresAt, String policyVersion,
                         String evidenceRef, Long reviewedBy) {

        boolean expired(LocalDateTime nowUtc) {
            return expiresAt != null && !expiresAt.isAfter(nowUtc);
        }
    }
}
