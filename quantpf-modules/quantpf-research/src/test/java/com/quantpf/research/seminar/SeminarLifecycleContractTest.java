package com.quantpf.research.seminar;

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.reference.ResearchReferenceService;
import com.quantpf.research.ta.SeminarTaBatchService;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.system.api.model.LoginUser;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

import static com.quantpf.research.seminar.SeminarModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SeminarLifecycleContractTest {
    @Test
    void canonicalDraftDeduplicatesAndRetainsExplicitIntent() {
        Input input = SeminarInputPolicy.input(valid(List.of("sse:600000", " SSE:600000 ")));
        assertEquals(List.of("SSE:600000"), input.symbolInputs());
        assertEquals("MEDIUM", input.researchPeriod());
        assertEquals("stock-research-v1", input.profile());
        assertEquals(20, input.options().maxSubjects());
    }

    @Test
    void deniesInvalidSchemaSymbolsAndIdentifiers() {
        assertEquals(SeminarErrors.INVALID_INPUT, assertThrows(ServiceException.class,
            () -> SeminarInputPolicy.input(valid(List.of("https://example.test")))).getCode());
        assertEquals(SeminarErrors.INVALID_INPUT, assertThrows(ServiceException.class,
            () -> SeminarInputPolicy.id("9223372036854775808")).getCode());
        assertEquals(SeminarErrors.INVALID_ENUM, assertThrows(ServiceException.class,
            () -> SeminarInputPolicy.input(new Input("v0", List.of("CN_STOCK"), null, null, null, null, null, null, null, null, null))).getCode());
    }

    @Test
    void detailIsFlatAndSnowflakesAndCodesAreString() {
        var summary = new Summary("9223372036854775807", "2026112518100000001", "2026112518100000001", "TDL-1",
            "9007199254740995", "PRIVATE",
            "Test", "DRAFT", "PENDING", null, "MEDIUM", "stock-research-v1", 0, false,
            Instant.parse("2026-11-25T10:10:00Z"), Instant.parse("2026-11-25T10:10:01Z"), 0L, 0L, 0L, 0L);
        var detail = new Detail(summary, valid(List.of()), null, null, null, null, null, null, null, null, null, null, null, null, false);
        var m = JsonMapper.builder().build();
        var tree = m.readTree(m.writeValueAsString(detail));
        assertTrue(tree.get("id").isString());
        assertTrue(tree.get("code").isString());
        assertEquals(summary.id(), tree.get("id").asString());
        assertTrue(tree.get("rowVersion").isNumber());
        assertFalse(tree.has("summary"));
        assertTrue(tree.has("input"));
    }

    @Test
    void deletedPagePermissionIsCheckedBeforeStorage() {
        var jdbc = mock(JdbcTemplate.class);
        var service = new SeminarTaskService(jdbc, mock(Snowflake.class), mock(ResearchReferenceService.class), mock(PlatformTransactionManager.class), new SeminarLocalMarketData(jdbc, 0), new SeminarFactorEvaluator(), mock(SeminarDispatchQueue.class), mock(SeminarTaBatchService.class));
        var denied = new ServiceException("denied");
        try (var stp = mockStatic(StpUtil.class)) {
            stp.when(() -> StpUtil.checkPermission("quant:research:seminar:restore")).thenThrow(denied);
            assertSame(denied, assertThrows(ServiceException.class, () -> service.page(1, 10, null, null, true)));
            verifyNoInteractions(jdbc);
        }
    }

    @Test
    void resolveDenialNeverTouchesInstrumentLedger() {
        var jdbc = mock(JdbcTemplate.class);
        var reference = mock(ResearchReferenceService.class);
        var service = new SeminarTaskService(jdbc, mock(Snowflake.class), reference, mock(PlatformTransactionManager.class), new SeminarLocalMarketData(jdbc, 0), new SeminarFactorEvaluator(), mock(SeminarDispatchQueue.class), mock(SeminarTaBatchService.class));
        var user = new LoginUser(); user.setUserId(42L);
        var denied = new ServiceException("denied", 400);
        doThrow(denied).when(reference).requireCapability("CN_STOCK", "STOCK", "RESOLVE");
        try (var login = mockStatic(LoginHelper.class)) {
            login.when(LoginHelper::getLoginUser).thenReturn(user);
            assertSame(denied, assertThrows(ServiceException.class,
                () -> service.resolveSymbols(new SymbolRequest(List.of("CN_STOCK"), List.of("600000")))));
            verifyNoInteractions(jdbc);
        }
    }

    private static Input valid(List<String> symbols) {
        return new Input("qpf.seminar-input.v1", List.of("CN_STOCK"), "SYMBOLS", symbols, null, null, null,
            "Compare point-in-time evidence", null, null, null);
    }
}
