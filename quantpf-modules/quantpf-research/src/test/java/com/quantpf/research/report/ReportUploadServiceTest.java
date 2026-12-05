package com.quantpf.research.report;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.seminar.SeminarArtifactStorage;
import com.quantpf.research.ta.TaWorkflowProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PS-1 上传服务（离网）。覆盖契约 §7.1 的拒绝路径、幂等复用、并发回查与落库取值。
 */
class ReportUploadServiceTest {

    private static final String PCODE = "2026120402000000001";
    private static final String TAS_CODE = "2026120420101000018";
    private static final byte[] BODY = "# 报告\n\n中性。\n".getBytes(StandardCharsets.UTF_8);
    private static final String SHA = HmacCanonical.sha256Hex(BODY);

    private final ReportArtifactRepository repository = mock(ReportArtifactRepository.class);
    private final SeminarArtifactStorage storage = mock(SeminarArtifactStorage.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<SeminarArtifactStorage> provider = mock(ObjectProvider.class);
    private final PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
    private final TaWorkflowProperties properties = new TaWorkflowProperties();

    @BeforeEach
    void setUp() {
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(provider.getIfAvailable()).thenReturn(storage);
    }

    private ReportUploadService service() {
        return new ReportUploadService(repository, provider, txManager, properties, new Snowflake(1, 1));
    }

    private static ReportForm form(String sha) {
        return new ReportForm(PCODE, TAS_CODE, "600000", "a_share", "RPT-20261204-001",
            "report-600000-001", "1", sha, ReportForm.SCHEMA);
    }

    private static ReportArtifactRepository.BatchRow batch() {
        return new ReportArtifactRepository.BatchRow(9L, 1761400000000028001L, "a_share", 7L);
    }

    private void givenHappyPath() {
        when(repository.findBatch(PCODE)).thenReturn(Optional.of(batch()));
        when(repository.findSubjectSymbol(anyLong(), anyString())).thenReturn(Optional.of("600000"));
        when(repository.findArtifact(anyLong(), anyString(), anyString())).thenReturn(Optional.empty());
        when(storage.stage(anyString(), any(), anyString()))
            .thenReturn(new SeminarArtifactStorage.Staged("minio", "k", "u", "text/markdown", BODY.length));
    }

    @Test
    @DisplayName("声明 sha 与实际不符 → 400 SHA_MISMATCH，且不 stage")
    void shaMismatch() {
        when(repository.findBatch(PCODE)).thenReturn(Optional.of(batch()));
        when(repository.findSubjectSymbol(anyLong(), anyString())).thenReturn(Optional.of("600000"));
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> service().upload(form("0".repeat(64)), BODY, "text/markdown", "req-1"));
        assertEquals("SHA_MISMATCH", ex.code());
        assertEquals(400, ex.status());
        verify(storage, never()).stage(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("超 20 MiB → 400 SIZE_EXCEEDED（不是 413），且不查库")
    void sizeExceeded() {
        byte[] big = new byte[(int) ReportUploadService.MAX_BYTES + 1];
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> service().upload(form(SHA), big, "text/markdown", "req-1"));
        assertEquals("SIZE_EXCEEDED", ex.code());
        assertEquals(400, ex.status());
        verify(repository, never()).findBatch(anyString());
    }

    @Test
    @DisplayName("PCode 无对应批次 → 404 PCODE_NOT_FOUND")
    void pcodeNotFound() {
        when(repository.findBatch(PCODE)).thenReturn(Optional.empty());
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> service().upload(form(SHA), BODY, "text/markdown", "req-1"));
        assertEquals("PCODE_NOT_FOUND", ex.code());
        assertEquals(404, ex.status());
    }

    @Test
    @DisplayName("market 与批次不一致 → 400 MARKET_MISMATCH")
    void marketMismatch() {
        when(repository.findBatch(PCODE))
            .thenReturn(Optional.of(new ReportArtifactRepository.BatchRow(9L, 1L, "us_share", 7L)));
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> service().upload(form(SHA), BODY, "text/markdown", "req-1"));
        assertEquals("MARKET_MISMATCH", ex.code());
    }

    @Test
    @DisplayName("symbol 与 (batch,tasCode) 归属不一致 → 400 INVALID_PARAM（不用 404/409 泄露存在性）")
    void symbolMismatch() {
        when(repository.findBatch(PCODE)).thenReturn(Optional.of(batch()));
        when(repository.findSubjectSymbol(anyLong(), anyString())).thenReturn(Optional.of("000001"));
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> service().upload(form(SHA), BODY, "text/markdown", "req-1"));
        assertEquals("INVALID_PARAM", ex.code());
        assertEquals(400, ex.status());
    }

    @Test
    @DisplayName("MIME 不在白名单 → 400 MIME_NOT_ALLOWED")
    void mimeNotAllowed() {
        when(repository.findBatch(PCODE)).thenReturn(Optional.of(batch()));
        when(repository.findSubjectSymbol(anyLong(), anyString())).thenReturn(Optional.of("600000"));
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> service().upload(form(SHA), BODY, "application/zip", "req-1"));
        assertEquals("MIME_NOT_ALLOWED", ex.code());
    }

    @Test
    @DisplayName("声明 JSON 但解析失败 → 400 MIME_NOT_ALLOWED")
    void declaredJsonButBroken() {
        byte[] broken = "{not json".getBytes(StandardCharsets.UTF_8);
        when(repository.findBatch(PCODE)).thenReturn(Optional.of(batch()));
        when(repository.findSubjectSymbol(anyLong(), anyString())).thenReturn(Optional.of("600000"));
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> service().upload(form(HmacCanonical.sha256Hex(broken)), broken, "application/json", "req-1"));
        assertEquals("MIME_NOT_ALLOWED", ex.code());
    }

    @Test
    @DisplayName("非 UTF-8 字节 → 400 MIME_NOT_ALLOWED")
    void notUtf8() {
        byte[] bad = new byte[] {(byte) 0xC3, (byte) 0x28};
        when(repository.findBatch(PCODE)).thenReturn(Optional.of(batch()));
        when(repository.findSubjectSymbol(anyLong(), anyString())).thenReturn(Optional.of("600000"));
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> service().upload(form(HmacCanonical.sha256Hex(bad)), bad, "text/plain", "req-1"));
        assertEquals("MIME_NOT_ALLOWED", ex.code());
    }

    @Test
    @DisplayName("未配置对象存储 → 503 STORAGE_UNAVAILABLE")
    void storageMissing() {
        givenHappyPath();
        when(provider.getIfAvailable()).thenReturn(null);
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> service().upload(form(SHA), BODY, "text/markdown", "req-1"));
        assertEquals("STORAGE_UNAVAILABLE", ex.code());
        assertEquals(503, ex.status());
    }

    @Test
    @DisplayName("幂等命中同内容 → 返回原 objectKey，且不新增行、不重复落盘")
    void reuseExisting() {
        when(repository.findBatch(PCODE)).thenReturn(Optional.of(batch()));
        when(repository.findSubjectSymbol(anyLong(), anyString())).thenReturn(Optional.of("600000"));
        when(repository.findArtifact(anyLong(), anyString(), anyString()))
            .thenReturn(Optional.of(new ReportVersionPolicy.Existing(7L, "quant/research/test/old.md", SHA,
                "RPT-20261204-001", "report-600000-001", java.time.Instant.parse("2026-12-04T08:00:00Z"))));
        ReportUploadService service = service();
        ReportUploadResult first = service.upload(form(SHA), BODY, "text/markdown", "req-1");
        ReportUploadResult second = service.upload(form(SHA), BODY, "text/markdown", "req-2");
        assertFalse(first.created());
        assertEquals("quant/research/test/old.md", first.objectKey());
        assertEquals(first.uploadedAt(), second.uploadedAt(), "F3-2 幂等两次 uploadedAt 必须完全相等（取库值）");
        assertEquals(java.time.Instant.parse("2026-12-04T08:00:00Z"), first.uploadedAt());
        verify(storage, never()).stage(anyString(), any(), anyString());
        verify(repository, never()).insertAvailable(any());
    }

    @Test
    @DisplayName("同版本不同内容 → 409 REPORT_IDENTITY_CONFLICT")
    void conflict() {
        when(repository.findBatch(PCODE)).thenReturn(Optional.of(batch()));
        when(repository.findSubjectSymbol(anyLong(), anyString())).thenReturn(Optional.of("600000"));
        when(repository.findArtifact(anyLong(), anyString(), anyString()))
            .thenReturn(Optional.of(new ReportVersionPolicy.Existing(7L, "quant/research/test/old.md",
                "a".repeat(64), "RPT-20261204-001", "report-600000-001", java.time.Instant.parse("2026-12-04T08:00:00Z"))));
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> service().upload(form(SHA), BODY, "text/markdown", "req-1"));
        assertEquals("REPORT_IDENTITY_CONFLICT", ex.code());
        assertEquals(409, ex.status());
    }

    @Test
    @DisplayName("并发撞唯一键 → 回查后返回既有 objectKey，不抛 500")
    void duplicateKeyFallsBackToRequery() {
        givenHappyPath();
        when(repository.findArtifact(anyLong(), anyString(), anyString()))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(new ReportVersionPolicy.Existing(7L, "quant/research/test/winner.md", SHA,
                "RPT-20261204-001", "report-600000-001", java.time.Instant.parse("2026-12-04T08:00:00Z"))));
        doThrow(new DuplicateKeyException("dup")).when(repository).insertAvailable(any());
        ReportUploadResult result = service().upload(form(SHA), BODY, "text/markdown", "req-1");
        assertEquals("quant/research/test/winner.md", result.objectKey());
        assertFalse(result.created());
    }

    @Test
    @DisplayName("成功审计 detail 只含白名单字段")
    void auditDetailWhitelist() {
        givenHappyPath();
        service().upload(form(SHA), BODY, "text/markdown", "req-1");
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(repository).auditSuccess(eq("req-1"), anyString(), detail.capture());
        String json = detail.getValue();
        for (String allowed : new String[] {"pcode", "tasCode", "artifactVersion", "sha256", "sizeBytes",
            "mime", "objectKey"}) {
            assertTrue(json.contains("\"" + allowed + "\""), "缺少白名单字段 " + allowed);
        }
        assertFalse(json.contains("# 报告"), "审计不得包含文件内容");
        assertFalse(json.toLowerCase().contains("secret"));
    }
}