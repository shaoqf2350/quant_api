package com.quantpf.research.ta;

import org.dromara.common.core.exception.ServiceException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 派发节流测试（详设 §6.10）。
 *
 * <p>计数口径必须落在数据库：这里只桩 {@code SELECT COUNT(*)}，不引入任何 JVM 计数器。</p>
 */
class SeminarTaThrottleTest {

    private static SeminarTaThrottle throttle(int count, int limit) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(SeminarTaThrottle.COUNT_SQL, Integer.class)).thenReturn(count);
        TaWorkflowProperties properties = new TaWorkflowProperties();
        properties.getThrottle().setMaxNonTerminal(limit);
        return new SeminarTaThrottle(jdbc, properties);
    }

    @Test
    @DisplayName("默认阈值 10（TA 容量 11 留 1 个余量）")
    void defaultLimit() {
        assertEquals(10, new TaWorkflowProperties().getThrottle().getMaxNonTerminal());
    }

    @Test
    @DisplayName("非终态 9 < 10 放行")
    void allowsBelowLimit() {
        assertDoesNotThrow(() -> throttle(9, 10).requireCapacity());
    }

    @Test
    @DisplayName("非终态 10 = 阈值时阻断，返回 503 语义")
    void blocksAtLimit() {
        var ex = assertThrows(ServiceException.class, () -> throttle(10, 10).requireCapacity());
        assertEquals(503, ex.getCode());
    }

    @Test
    @DisplayName("非终态 11 > 阈值时仍阻断")
    void blocksAboveLimit() {
        var ex = assertThrows(ServiceException.class, () -> throttle(11, 10).requireCapacity());
        assertEquals(503, ex.getCode());
    }

    @Test
    @DisplayName("阈值放到 11 时，10 个放行")
    void customLimitEleven() {
        assertDoesNotThrow(() -> throttle(10, 11).requireCapacity());
        var ex = assertThrows(ServiceException.class, () -> throttle(11, 11).requireCapacity());
        assertEquals(503, ex.getCode());
    }

    @Test
    @DisplayName("计数口径：PENDING 且无 outbox 的批次不占额度（它就是补偿对象）")
    void countSqlExcludesBatchesWithoutOutbox() {
        String sql = SeminarTaThrottle.COUNT_SQL;
        assertTrue(sql.contains("b.status IN ('SUBMITTED','ACCEPTED','RUNNING')"), "只算真的在 TA 手上的批次");
        assertTrue(sql.contains("o.event_type='SEMINAR_TA_SUBMIT'"), "只认 TA-1 投递行");
        assertTrue(sql.contains("o.status IN ('PENDING','PROCESSING','RETRY','SENT')"), "已入队即占用额度");
        assertTrue(sql.contains("o.ta_batch_id=b.pk_id"), "EXISTS 必须关联到批次");
        assertFalse(sql.contains("('PENDING','SUBMITTED','ACCEPTED','RUNNING')"), "不得再按批次状态整体计入 PENDING");
    }
}