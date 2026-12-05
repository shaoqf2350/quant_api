package com.quantpf.web.controller.message;

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.lang.Snowflake;
import com.quantpf.domain.research.message.ResearchMessageModels.Command;
import com.quantpf.domain.research.message.ResearchMessageModels.Draft;
import com.quantpf.research.reference.ResearchReferenceService;
import com.quantpf.web.controller.ResearchSandbox;
import org.dromara.common.core.enums.UserType;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.system.api.model.LoginUser;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringJUnitConfig({ResearchMessageAuthenticityTest.JsonTestConfig.class, org.dromara.common.core.utils.SpringUtils.class})
class ResearchMessageAuthenticityTest {
    static class JsonTestConfig {
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-11-26T10:30:00");

    @Test
    void acceptsExactDecimalsWithoutRounding() {
        assertNull(ResearchMessageService.parseAuthenticityScore(null));
        assertNull(ResearchMessageService.parseAuthenticityScore(" "));
        for (String value : new String[]{"0", "87.25", "100.00"}) {
            assertEquals(new BigDecimal(value).setScale(2), ResearchMessageService.parseAuthenticityScore(value));
        }
        for (String invalid : new String[]{"-1", "101", "100.01", "100.001", "0.000", "1e1"}) {
            assertThrows(ServiceException.class, () -> ResearchMessageService.parseAuthenticityScore(invalid), invalid);
        }
    }

    @Test
    void requiresBothEvidenceFieldsBeforeWriting() {
        var store = mock(ResearchMessageStore.class);
        when(store.one("SELECT UTC_TIMESTAMP(3) AS current_utc")).thenReturn(Map.of("current_utc", NOW));
        var service = new ResearchMessageService(store, mock(ResearchReferenceService.class), mock(ResearchMessageOss.class), mock(Snowflake.class));
        try (var permissions = mockStatic(StpUtil.class); var login = mockStatic(LoginHelper.class)) {
            login.when(LoginHelper::getLoginUser).thenReturn(actor());
            assertThrows(ServiceException.class, () -> service.create(draft("87.25", null, "review-v1")));
            assertThrows(ServiceException.class, () -> service.create(draft(null, "A source reference", null)));
            assertThrows(ServiceException.class, () -> service.create(draft("0", "A source reference", "\t")));
        }
        verify(store, never()).update(anyString(), any(MapSqlParameterSource.class));
    }

    @Test
    void editUsesTheCurrentEditorRatherThanTheMessageOwner() {
        var store = mock(ResearchMessageStore.class);
        when(store.one("SELECT UTC_TIMESTAMP(3) AS current_utc")).thenReturn(Map.of("current_utc", NOW));
        var saved = new HashMap<String, Object>();
        saved.put("pk_id", 99L); saved.put("create_by", 42L); saved.put("row_version", 3L);
        saved.put("status", "PUBLISHED"); saved.put("origin_type", "MANUAL");
        saved.put("content_version", 1); saved.put("published_version_no", 1);
        when(store.one(contains("FOR UPDATE"), any(Object[].class))).thenReturn(saved);
        when(store.update(anyString(), any(MapSqlParameterSource.class))).thenReturn(1);
        when(store.update(anyString(), any(Object[].class))).thenReturn(1);
        var service = new ResearchMessageService(store, mock(ResearchReferenceService.class), mock(ResearchMessageOss.class), mock(Snowflake.class));
        var receipt = new Draft("3", "news", null, "Test", null, "INTERNATIONAL", null, null, null, null,
            Instant.parse("2026-11-26T09:00:00Z"), Instant.parse("2026-11-26T09:00:00Z"), "Asia/Shanghai", "text",
            null, null, null, null, null, null, null, "0", "A source reference", "review-v1");
        try (var permissions = mockStatic(StpUtil.class); var login = mockStatic(LoginHelper.class)) {
            login.when(LoginHelper::getLoginUser).thenReturn(actor());
            login.when(() -> LoginHelper.isSuperAdmin(7L)).thenReturn(true);
            assertEquals(1, service.edit(99, receipt).publishedVersionNo());
        }
        var fields = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(store).update(startsWith("UPDATE quantpf_research_message SET"), fields.capture());
        var scored = fields.getValue();
        assertEquals(new BigDecimal("0.00"), scored.getValue("authenticity_score"));
        assertEquals("A source reference", scored.getValue("authenticity_basis"));
        assertEquals("review-v1", scored.getValue("authenticity_method"));
        assertEquals(7L, scored.getValue("authenticity_reviewer_id"));
        assertEquals(NOW, scored.getValue("authenticity_reviewed_at"));
    }

    @Test
    void mysqlRoundTripKeepsPublishedEvidenceImmutable() {
        var ds = ResearchSandbox.dataSource();
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var store = new ResearchMessageStore(jdbc);
        var service = new ResearchMessageService(store, mock(ResearchReferenceService.class), mock(ResearchMessageOss.class), new Snowflake(23, 19));
        try (var permissions = mockStatic(StpUtil.class); var login = mockStatic(LoginHelper.class)) {
            login.when(LoginHelper::getLoginUser).thenReturn(actor());
            permissions.when(() -> StpUtil.hasPermission("quant:research:message:edit")).thenReturn(true);
            tx.executeWithoutResult(status -> {
                status.setRollbackOnly();
                var receipt = service.create(draft(null, null, null));
                long id = Long.parseLong(receipt.id());
                receipt = service.reviewAuthenticity(id, new com.quantpf.domain.research.message.ResearchMessageModels.AuthenticityReview(
                    receipt.rowVersion(), "87.25", "Textual evidence reference A", "manual-v1", "Sandbox evidence review"));
                var working = metadata(service.detail(id, true));
                assertEquals("87.25", working.get("authenticityScore"));
                assertEquals("7", working.get("authenticityReviewerId"));
                assertNotNull(working.get("authenticityReviewedAt"));
                var published = service.publish(id, new Command(receipt.rowVersion(), "Explicit test confirmation", true));
                var newDraft = service.edit(id, draft(published.rowVersion(), "0", "Second evidence", "manual-v2"));
                assertEquals("0.00", metadata(service.detail(id, true)).get("authenticityScore"));
                var publicMetadata = org.dromara.common.json.utils.JsonUtils.getJsonMapper().valueToTree(service.detail(id, false)).path("metadata");
                assertEquals("87.25", publicMetadata.path("authenticityScore").asText());
                assertEquals("Textual evidence reference A", publicMetadata.path("authenticityBasis").asText());
                assertFalse(publicMetadata.has("authenticityReviewerId"));
                service.edit(id, draft(newDraft.rowVersion(), null, null, null));
                var unscored = metadata(service.detail(id, true));
                assertNull(unscored.get("authenticityScore"));
                assertNull(unscored.get("authenticityReviewedAt"));
            });
        }
    }

    private static Map<?, ?> metadata(Map<String, Object> detail) { return (Map<?, ?>) detail.get("metadata"); }

    private static LoginUser actor() {
        var login = new LoginUser(); login.setUserId(7L); login.setUserType(UserType.SYS_USER.getUserType()); return login;
    }

    private static Draft draft(String score, String basis, String method) { return draft(null, score, basis, method); }

    private static Draft draft(String expectedVersion, String score, String basis, String method) {
        var time = Instant.parse("2026-11-26T09:00:00Z");
        return new Draft(expectedVersion, "news", null, "Test", null, "INTERNATIONAL", null, null, null, null, time, time,
            "Asia/Shanghai", "text", null, null, null, null, null, null, null, score, basis, method);
    }
}
