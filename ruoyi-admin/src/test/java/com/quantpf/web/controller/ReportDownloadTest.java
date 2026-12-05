package com.quantpf.web.controller;

import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.integration.security.IntegrationAuthException;
import com.quantpf.research.integration.security.IntegrationChannel;
import com.quantpf.research.integration.security.IntegrationHmacService;
import com.quantpf.research.integration.security.IntegrationKeyService;
import com.quantpf.research.report.ReportArtifactRepository;
import com.quantpf.research.report.ReportDownloadService;
import com.quantpf.research.seminar.SeminarArtifactStorage;
import com.quantpf.research.ta.TaWorkflowProperties;
import com.quantpf.web.integration.IntegrationErrorWriter;
import com.quantpf.web.integration.IntegrationInboundVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 4B-1 模式 A 下载（离网）。
 *
 * <p>T1 三态不拦 / T2 版本选择不看字符串 / T3 验签失败不读对象 /
 * T4 404-403-409 三态区分 / T5 完整性失败 503 / T6 响应头。</p>
 */
class ReportDownloadTest {

    private static final String PCODE = "2026120402000000001";
    private static final String TAS = "2026120420101000018";
    private static final String PATH = ReportDownloadController.PATH;
    private static final byte[] BODY = "# 报告\n\n中性。\n".getBytes(StandardCharsets.UTF_8);
    private static final String SHA = HmacCanonical.sha256Hex(BODY);
    private static final Instant NEWER = Instant.parse("2026-12-04T10:00:00Z");
    private static final Instant OLDER = Instant.parse("2026-12-04T08:00:00Z");

    private final IntegrationInboundVerifier verifier = mock(IntegrationInboundVerifier.class);
    private final ReportArtifactRepository repository = mock(ReportArtifactRepository.class);
    private final SeminarArtifactStorage storage = mock(SeminarArtifactStorage.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<SeminarArtifactStorage> provider = mock(ObjectProvider.class);
    private final IntegrationErrorWriter errors = new IntegrationErrorWriter();
    private final TaWorkflowProperties properties = new TaWorkflowProperties();

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        properties.getTarget().setEnvironment("TEST");
        when(provider.getIfAvailable()).thenReturn(storage);
        when(verifier.verifyJson(any(), any())).thenReturn(verified());
        when(repository.findBatch(PCODE)).thenReturn(Optional.of(
            new ReportArtifactRepository.BatchRow(9L, 1761400000000028001L, "a_share", 7L)));
        when(repository.findSubjectSymbol(anyLong(), anyString())).thenReturn(Optional.of("600000"));
        when(storage.read(anyLong(), anyString(), anyInt())).thenAnswer(inv -> BODY);
        var service = new ReportDownloadService(repository, provider, properties);
        mvc = MockMvcBuilders.standaloneSetup(new ReportDownloadController(verifier, errors, service)).build();
    }

    private static IntegrationHmacService.Verified verified() {
        return new IntegrationHmacService.Verified(new IntegrationKeyService.KeyMaterial("ta-ps-key",
            IntegrationChannel.TA_PS, "test", "tradingagents", "dify-ta-workflow", new byte[32],
            Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2027-01-01T00:00:00Z")),
            Instant.now(), "nonce-abcdefghijklmnop", "req-1", false);
    }

    private static ReportArtifactRepository.DownloadCandidate candidate(long id, String version, String review,
                                                                       String state, String validation,
                                                                       Instant availableAt, String sha,
                                                                       long bytes) {
        return new ReportArtifactRepository.DownloadCandidate(id, 1000L + id,
            "quant/research/test/seminars/1/" + TAS + "/" + sha + ".md", sha, bytes, "text/markdown", state,
            validation, review, "tradingagents", "test", version, availableAt);
    }

    private static ReportArtifactRepository.DownloadCandidate ok(long id, String version, String review) {
        return candidate(id, version, review, "AVAILABLE", "PASSED", NEWER, SHA, BODY.length);
    }

    @Test
    @DisplayName("T1 三态 humanReview PENDING/APPROVED/REJECTED 都返回 200 且 sha 一致")
    void allReviewStatesDownloadable() throws Exception {
        for (String review : List.of("PENDING", "APPROVED", "REJECTED")) {
            when(repository.findDownloadCandidates(9L, TAS)).thenReturn(List.of(ok(1L, "1", review)));
            mvc.perform(get(PATH, PCODE, TAS))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-SHA256", SHA))
                .andExpect(content().bytes(BODY));
        }
    }

    @Test
    @DisplayName("T2 版本 '9' 与 '10'：取 available_at 更新的 '10'（证明未按字符串排序）")
    void picksNewestByAvailableAt() throws Exception {
        byte[] v10 = "# v10\n".getBytes(StandardCharsets.UTF_8);
        String sha10 = HmacCanonical.sha256Hex(v10);
        when(repository.findDownloadCandidates(9L, TAS)).thenReturn(List.of(
            candidate(2L, "10", "PENDING", "AVAILABLE", "PASSED", NEWER, sha10, v10.length),
            candidate(1L, "9", "PENDING", "AVAILABLE", "PASSED", OLDER, SHA, BODY.length)));
        when(storage.read(anyLong(), anyString(), anyInt())).thenReturn(v10);
        mvc.perform(get(PATH, PCODE, TAS))
            .andExpect(status().isOk())
            .andExpect(header().string("X-Content-SHA256", sha10))
            .andExpect(content().bytes(v10));
    }

    @Test
    @DisplayName("T3 验签失败 → 401，且一次都不读对象")
    void authFailureDoesNotRead() throws Exception {
        when(verifier.verifyJson(any(), any())).thenThrow(IntegrationAuthException.signatureInvalid());
        mvc.perform(get(PATH, PCODE, TAS))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.error.code").value("AUTH_SIGNATURE_INVALID"));
        verify(storage, never()).read(anyLong(), anyString(), anyInt());
        verify(repository, never()).findBatch(anyString());
    }

    @Test
    @DisplayName("T4 无批次 404 / 归属不符 403 / 未就绪 409")
    void distinctFailureCodes() throws Exception {
        when(repository.findBatch(PCODE)).thenReturn(Optional.empty());
        mvc.perform(get(PATH, PCODE, TAS))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));

        when(repository.findBatch(PCODE)).thenReturn(Optional.of(
            new ReportArtifactRepository.BatchRow(9L, 1L, "a_share", 7L)));
        when(repository.findSubjectSymbol(anyLong(), anyString())).thenReturn(Optional.empty());
        mvc.perform(get(PATH, PCODE, TAS))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        when(repository.findSubjectSymbol(anyLong(), anyString())).thenReturn(Optional.of("600000"));
        when(repository.findDownloadCandidates(9L, TAS)).thenReturn(List.of(
            candidate(3L, "1", "PENDING", "FAILED", "PENDING", NEWER, SHA, BODY.length)));
        mvc.perform(get(PATH, PCODE, TAS))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.error.code").value("NOT_READY"));
    }

    @Test
    @DisplayName("T5 字节数被篡改 → 503 STORAGE_UNAVAILABLE（不是 404）")
    void corruptedBytesMapTo503() throws Exception {
        when(repository.findDownloadCandidates(9L, TAS)).thenReturn(List.of(
            candidate(4L, "1", "PENDING", "AVAILABLE", "PASSED", NEWER, SHA, BODY.length)));
        when(storage.read(anyLong(), anyString(), anyInt())).thenReturn(new byte[] {1, 2, 3});
        mvc.perform(get(PATH, PCODE, TAS))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.error.code").value("STORAGE_UNAVAILABLE"))
            .andExpect(jsonPath("$.error.retryable").value(true));
    }

    @Test
    @DisplayName("T6 200 响应头：X-Content-SHA256 / no-store / 文件名 / octet-stream")
    void responseHeaders() throws Exception {
        when(repository.findDownloadCandidates(9L, TAS)).thenReturn(List.of(ok(5L, "1", "PENDING")));
        mvc.perform(get(PATH, PCODE, TAS))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Type", "application/octet-stream"))
            .andExpect(header().string("Content-Disposition",
                "attachment; filename=\"report-" + PCODE + "-" + TAS + ".md\""))
            .andExpect(header().string("X-Content-SHA256", SHA))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().longValue("Content-Length", BODY.length));
        assertEquals("test", properties.getTarget().getEnvironment().toLowerCase());
    }
}