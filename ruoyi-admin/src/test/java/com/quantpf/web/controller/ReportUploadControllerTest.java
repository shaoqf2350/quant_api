package com.quantpf.web.controller;

import com.quantpf.research.integration.security.IntegrationAuthException;
import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.report.ReportForm;
import com.quantpf.research.report.ReportUploadResult;
import com.quantpf.research.report.ReportUploadService;
import com.quantpf.web.integration.IntegrationErrorWriter;
import com.quantpf.web.integration.IntegrationInboundVerifier;
import org.junit.jupiter.api.DisplayName;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * PS-1 控制器（离网）：验签先于一切副作用、错误码按端点区分。
 */
class ReportUploadControllerTest {

    private static final byte[] BODY = "hello".getBytes(StandardCharsets.UTF_8);
    private static final String SHA = HmacCanonical.sha256Hex(BODY);
    private static final String PATH = ReportUploadController.PATH;

    private final IntegrationInboundVerifier verifier = mock(IntegrationInboundVerifier.class);
    private final ReportUploadService service = mock(ReportUploadService.class);
    private final IntegrationErrorWriter errors = new IntegrationErrorWriter();

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new ReportUploadController(verifier, errors, service))
            .setControllerAdvice(new ReportUploadExceptionHandler(errors))
            .build();
    }

    private static MockMultipartFile file() {
        return new MockMultipartFile("file", "report.md", "text/markdown", BODY);
    }

    @Test
    @DisplayName("验签失败 → 401 AUTH_SIGNATURE_INVALID，且不进 Service（不落库/不落 OSS）")
    void authFailureStopsBeforeService() throws Exception {
        when(verifier.verifyMultipart(any(), any(), any()))
            .thenThrow(IntegrationAuthException.signatureInvalid());
        mvc().perform(multipart(PATH).file(file())
                .param("PCode", "2026120402000000001")
                .param("TASCode", "2026120420101000018")
                .param("symbol", "600000")
                .param("market", "a_share")
                .param("externalReportId", "RPT-1")
                .param("externalArtifactKey", "report-600000-001")
                .param("artifactVersion", "1")
                .param("sha256", SHA)
                .param("schemaVersion", ReportForm.SCHEMA)
                .header("X-Request-Id", "req-auth"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.ok").value(false))
            .andExpect(jsonPath("$.error.code").value("AUTH_SIGNATURE_INVALID"));
        verify(service, never()).upload(any(), any(), anyString(), anyString());
        System.out.println("EVIDENCE-3 VERIFY_FAILED: service.upload CALLS=0（无落库/无 stage/无成功审计）");
    }

    @Test
    @DisplayName("格式不合法 → 400 INVALID_PARAM，且根本不验签")
    void formatRejectedBeforeVerify() throws Exception {
        mvc().perform(multipart(PATH).file(file())
                .param("PCode", "123")
                .param("TASCode", "2026120420101000018")
                .param("symbol", "600000")
                .param("market", "a_share")
                .param("externalReportId", "RPT-1")
                .param("externalArtifactKey", "report-600000-001")
                .param("artifactVersion", "1")
                .param("sha256", SHA)
                .param("schemaVersion", ReportForm.SCHEMA))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error.code").value("INVALID_PARAM"));
        verify(verifier, never()).verifyMultipart(any(), any(), any());
    }

    @Test
    @DisplayName("成功 → 200 ok:true + objectKey/sha256/mime/uploadedAt")
    void success() throws Exception {
        when(verifier.verifyMultipart(any(), any(), any())).thenReturn(null);
        when(service.upload(any(), any(), anyString(), anyString())).thenReturn(
            new ReportUploadResult("quant/research/test/seminars/1/x/abc.md", SHA, BODY.length, "text/markdown",
                Instant.parse("2026-12-04T08:00:00Z"), true));
        mvc().perform(multipart(PATH).file(file())
                .param("PCode", "2026120402000000001")
                .param("TASCode", "2026120420101000018")
                .param("symbol", "600000")
                .param("market", "a_share")
                .param("externalReportId", "RPT-1")
                .param("externalArtifactKey", "report-600000-001")
                .param("artifactVersion", "1")
                .param("sha256", SHA)
                .param("schemaVersion", ReportForm.SCHEMA)
                .header("X-Request-Id", "req-ok"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.ok").value(true))
            .andExpect(jsonPath("$.objectKey").value("quant/research/test/seminars/1/x/abc.md"))
            .andExpect(jsonPath("$.mime").value("text/markdown"));
    }

    @Test
    @DisplayName("F3-1 缺 X-Request-Id 时生成 ps1- 前缀并贯穿审计")
    void generatesRequestIdWhenMissing() throws Exception {
        when(verifier.verifyMultipart(any(), any(), any())).thenReturn(null);
        when(service.upload(any(), any(), anyString(), anyString())).thenReturn(
            new ReportUploadResult("quant/research/test/a.md", SHA, BODY.length, "text/markdown",
                Instant.parse("2026-12-04T08:00:00Z"), true));
        mvc().perform(multipart(PATH).file(file())
                .param("PCode", "2026120402000000001")
                .param("TASCode", "2026120420101000018")
                .param("symbol", "600000")
                .param("market", "a_share")
                .param("externalReportId", "RPT-1")
                .param("externalArtifactKey", "report-600000-001")
                .param("artifactVersion", "1")
                .param("sha256", SHA)
                .param("schemaVersion", ReportForm.SCHEMA))
            .andExpect(status().isOk());
        ArgumentCaptor<String> requestId = ArgumentCaptor.forClass(String.class);
        verify(service).upload(any(), any(), anyString(), requestId.capture());
        assertTrue(requestId.getValue().startsWith("ps1-"), "F3-1 必须生成 ps1- 前缀");
        assertEquals(20, requestId.getValue().length(), "ps1- + 16 位 hex");
        System.out.println("EVIDENCE-F3-1 GENERATED_REQUEST_ID=" + requestId.getValue());
    }

    @Test
    @DisplayName("容器超限 → 400 SIZE_EXCEEDED（不是 413、不是 500）")
    void containerLimitMapsTo400() {
        ResponseEntity<Map<String, Object>> response =
            new ReportUploadExceptionHandler(errors).tooLarge(new MaxUploadSizeExceededException(21L * 1024 * 1024));
        assertEquals(400, response.getStatusCode().value());
        assertEquals(false, response.getBody().get("ok"));
        assertEquals("SIZE_EXCEEDED", ((Map<?, ?>) response.getBody().get("error")).get("code"));
        System.out.println("EVIDENCE-4 CONTAINER_LIMIT_STATUS=" + response.getStatusCode().value()
            + " CODE=" + ((Map<?, ?>) response.getBody().get("error")).get("code"));
    }
}