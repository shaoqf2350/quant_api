package com.quantpf.research.validation;

import com.quantpf.domain.entity.AiResearchDraft;
import com.quantpf.domain.entity.DataRawSnapshot;
import com.quantpf.domain.entity.DataSource;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.persistence.mapper.DataRawSnapshotMapper;
import com.quantpf.domain.persistence.mapper.DataSourceMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

class SafetyValidatorsTest {

    @Test
    void missingCitationsCannotPass() {
        var mapper = mock(DataRawSnapshotMapper.class);
        var result = new CitationValidator(new MaterialRefResolver(mapper))
            .validate(context(Map.of("summary", "解释，不伪造事实候选")));
        assertFalse(result.isPassed());
        assertEquals("SOURCE_UNRESOLVED", result.getErrorCode());
        verifyNoInteractions(mapper);
    }

    @Test
    void modelCannotExpandTaskMaterialScope() {
        var mapper = mock(DataRawSnapshotMapper.class);
        var allowed = snapshot(1L);
        var outside = snapshot(2L);
        when(mapper.selectBatchIds(anyCollection())).thenReturn(List.of(allowed), List.of(outside));
        var result = new CitationValidator(new MaterialRefResolver(mapper)).validate(context(Map.of(
            "materialIds", "2", "citations", List.of(Map.of("materialId", 2L, "quote", "原文", "contentHash", "hash")))));
        assertFalse(result.isPassed());
        assertTrue(result.getDetail().contains("超出任务允许范围"));
    }

    @Test
    void missingTaskScopeCannotBeReplacedByModelScope() {
        var mapper = mock(DataRawSnapshotMapper.class);
        var ctx = context(Map.of("materialIds", "1", "citations", List.of(Map.of("materialId", 1L))));
        ctx.getTask().setMaterialIds(null);
        var result = new CitationValidator(new MaterialRefResolver(mapper)).validate(ctx);
        assertFalse(result.isPassed());
        assertTrue(result.getDetail().contains("未冻结"));
        verifyNoInteractions(mapper);
    }

    @Test
    void unrelatedFactCannotBorrowAnotherCitationsReference() {
        var mapper = mock(DataRawSnapshotMapper.class);
        when(mapper.selectBatchIds(anyCollection())).thenReturn(List.of(snapshot(1L)));
        var result = new CitationValidator(new MaterialRefResolver(mapper)).validate(context(Map.of(
            "citations", List.of(Map.of("materialId", 1L, "quote", "原文", "contentHash", hash())),
            "factCandidates", List.of(Map.of("statement", "无独立证据的事实")))));
        assertFalse(result.isPassed());
        assertTrue(result.getDetail().contains("缺少独立材料引用"));
    }

    @Test
    void missingQuoteVersionIsBlocked() {
        var result = citation(Map.of("materialId", 1L, "quote", "原文"));
        assertFalse(result.isPassed());
        assertTrue(result.getDetail().contains("未指定 contentHash"));
    }

    @Test
    void wrongContentVersionIsBlocked() {
        var result = citation(Map.of("materialId", 1L, "quote", "原文", "contentHash", "wrong"));
        assertFalse(result.isPassed());
        assertTrue(result.getDetail().contains("内容版本与任务材料不一致"));
    }

    @Test
    void validReferenceAndModelQuoteDoNotProveTrueQuoteOrSupport() {
        var result = citation(Map.of("materialId", 1L, "quote", "模型编造片段", "contentHash", hash(),
            "supportVerified", true));
        assertFalse(result.isPassed());
        assertTrue(result.getDetail().contains("原文无法定位引文"));
        assertTrue(result.getDetail().contains("人工核验"));
    }

    @Test
    void authoritativeTextHashAndQuoteOnlyPermitDraftNotFactVerification() {
        var mapper = mock(DataRawSnapshotMapper.class);
        when(mapper.selectBatchIds(anyCollection())).thenReturn(List.of(snapshot(1L)));
        var ctx = context(Map.of("citations", List.of(Map.of("materialId", 1L, "quote", "原文", "contentHash", hash()))));
        ctx.getDraft().setValidationStatus("PENDING");
        var result = new CitationValidator(new MaterialRefResolver(mapper)).validate(ctx);
        assertTrue(result.isPassed());
        assertTrue(result.getDetail().contains("仍须人工核验"));
        assertEquals("PENDING", ctx.getDraft().getValidationStatus());
    }

    @Test
    void citationWithoutQuoteIsBlocked() {
        var result = citation(Map.of("materialId", 1L, "contentHash", "hash"));
        assertFalse(result.isPassed());
        assertTrue(result.getDetail().contains("未附原文片段"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"PENDING", "UNKNOWN", "DENIED", "AUTHORIZED", "AVAILABLE"})
    void unknownAuthorizationIsNotPositiveAuthorization(String auth) {
        var mapper = sourceMapper();
        var snapshot = snapshot(1L);
        snapshot.setAuthorizationStatus(auth);
        var result = new AuthorizationValidator(mapper).validate(materials(snapshot));
        assertFalse(result.isPassed());
        assertEquals("AUTHORIZATION_BLOCKED", result.getErrorCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"CONFIRMED", "PERSONAL_RESEARCH_ALLOWED"})
    void existingResearchAuthorizationSemanticsPassWithUsableSource(String auth) {
        var snapshot = snapshot(1L);
        snapshot.setAuthorizationStatus(auth);
        assertTrue(new AuthorizationValidator(sourceMapper()).validate(materials(snapshot)).isPassed());
    }

    @Test
    void missingSourceIsBlockedEvenWithConfirmedMaterial() {
        var mapper = mock(DataSourceMapper.class);
        when(mapper.selectBatchIds(anyCollection())).thenReturn(List.of());
        var result = new AuthorizationValidator(mapper).validate(materials(snapshot(1L)));
        assertFalse(result.isPassed());
        assertTrue(result.getDetail().contains("来源[10]不存在"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DRAFT", "PENDING_CONFIRMATION", "EXPIRED", "SUSPENDED", "RETIRED", "UNKNOWN"})
    void unusableOrUnknownSourceLifecycleIsBlocked(String status) {
        var mapper = mock(DataSourceMapper.class);
        var source = source();
        source.setStatus(status);
        when(mapper.selectBatchIds(anyCollection())).thenReturn(List.of(source));
        assertFalse(new AuthorizationValidator(mapper).validate(materials(snapshot(1L))).isPassed());
    }

    @Test
    void expiredContractCannotPassBecauseStatusIsStillActive() {
        var mapper = mock(DataSourceMapper.class);
        var source = source();
        source.setExpiryDate(LocalDate.now().minusDays(1));
        when(mapper.selectBatchIds(anyCollection())).thenReturn(List.of(source));
        assertFalse(new AuthorizationValidator(mapper).validate(materials(snapshot(1L))).isPassed());
    }

    @Test
    void missingResolvedMaterialsCannotSkipAuthorizationOrTimeCheck() {
        var ctx = context(Map.of());
        assertFalse(new AuthorizationValidator(mock(DataSourceMapper.class)).validate(ctx).isPassed());
        assertFalse(new TimeVisibilityValidator().validate(ctx).isPassed());
    }

    @Test
    void missingAsOfOrAvailabilityCannotSkipPointInTimeCheck() {
        var ctx = materials(snapshot(1L));
        ctx.getTask().setAsOfTime(null);
        assertFalse(new TimeVisibilityValidator().validate(ctx).isPassed());
        ctx.getTask().setAsOfTime(LocalDateTime.of(2026, 1, 1, 12, 0));
        var snapshot = snapshot(1L);
        snapshot.setAvailableAt(null);
        ctx.putAttribute(CitationValidator.ATTR_MATERIALS, Map.of("1", snapshot));
        assertFalse(new TimeVisibilityValidator().validate(ctx).isPassed());
    }

    @Test
    void futureAvailabilityAndObservationAreBlocked() {
        var snapshot = snapshot(1L);
        snapshot.setAvailableAt(LocalDateTime.of(2026, 1, 1, 12, 1));
        assertFalse(new TimeVisibilityValidator().validate(materials(snapshot)).isPassed());
        snapshot.setAvailableAt(LocalDateTime.of(2026, 1, 1, 11, 0));
        snapshot.setObservedAt(LocalDateTime.of(2026, 1, 1, 12, 1));
        assertFalse(new TimeVisibilityValidator().validate(materials(snapshot)).isPassed());
        snapshot.setObservedAt(LocalDateTime.of(2026, 1, 1, 11, 0));
        assertTrue(new TimeVisibilityValidator().validate(materials(snapshot)).isPassed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"RESEARCH_QA", "EVENT_IMPACT_ANALYSIS", "TRADING_AGENTS_DEBATE", "REVIEW_SUMMARY"})
    void nonExtractionTasksDoNotRequireFabricatedFacts(String type) {
        var ctx = context(Map.of("summary", "基于既有事实解释影响，仍需引用门禁"));
        ctx.getTask().setTaskType(type);
        assertTrue(new SchemaValidator().validate(ctx).isPassed());
    }

    @Test
    void extractionRequiresFactsButEmptyBodiesAreNotOutputs() {
        var ctx = context(Map.of("summary", "无事实"));
        ctx.getTask().setTaskType("EVENT_FACT_EXTRACTION");
        assertFalse(new SchemaValidator().validate(ctx).isPassed());
        ctx = context(Map.of("factCandidates", List.of(), "messages", "[]", "predictionDraft", Map.of()));
        assertFalse(new SchemaValidator().validate(ctx).isPassed());
        ctx = context(Map.of("factCandidates", List.of(Map.of("statement", "事件发生"))));
        ctx.getTask().setTaskType("EVENT_FACT_EXTRACTION");
        assertTrue(new SchemaValidator().validate(ctx).isPassed());
    }

    private DraftValidationResult citation(Map<String, Object> item) {
        var mapper = mock(DataRawSnapshotMapper.class);
        when(mapper.selectBatchIds(anyCollection())).thenReturn(List.of(snapshot(1L)));
        return new CitationValidator(new MaterialRefResolver(mapper))
            .validate(context(Map.of("citations", List.of(item))));
    }

    private DraftValidationContext materials(DataRawSnapshot snapshot) {
        var ctx = context(Map.of());
        ctx.putAttribute(CitationValidator.ATTR_MATERIALS, Map.of("1", snapshot));
        return ctx;
    }

    private DraftValidationContext context(Map<String, Object> outputs) {
        var task = new ResearchTask();
        task.setPkId(100L);
        task.setMaterialIds("1");
        task.setTaskType("RESEARCH_QA");
        task.setAsOfTime(LocalDateTime.of(2026, 1, 1, 12, 0));
        return new DraftValidationContext(task, new AiResearchDraft(), outputs);
    }

    private DataRawSnapshot snapshot(Long id) {
        var snapshot = new DataRawSnapshot();
        snapshot.setPkId(id);
        snapshot.setSourceId(10L);
        snapshot.setContentHash(hash());
        snapshot.setRawContent("这是权威原文，供人工核验。");
        snapshot.setAuthorizationStatus("CONFIRMED");
        snapshot.setPublishedAt(LocalDateTime.of(2026, 1, 1, 10, 0));
        snapshot.setAvailableAt(LocalDateTime.of(2026, 1, 1, 11, 0));
        return snapshot;
    }

    private static String hash() {
        return cn.hutool.crypto.digest.DigestUtil.sha256Hex("这是权威原文，供人工核验。");
    }

    private DataSource source() {
        var source = new DataSource();
        source.setPkId(10L);
        source.setStatus("ACTIVE");
        return source;
    }

    private DataSourceMapper sourceMapper() {
        var mapper = mock(DataSourceMapper.class);
        when(mapper.selectBatchIds(anyCollection())).thenReturn(List.of(source()));
        return mapper;
    }
}
