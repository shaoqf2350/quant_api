package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.research.seminar.SeminarModels.*;
import com.quantpf.research.seminar.SeminarArtifactReader;
import com.quantpf.research.seminar.SeminarBriefReviewService;
import com.quantpf.research.seminar.SeminarTaskService;
import com.quantpf.research.report.ReportArtifactRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.redis.annotation.RepeatSubmit;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.common.web.interceptor.SuppressRequestParameterLog;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Local persisted seminar lifecycle. Private input and command bodies are not recorded in framework operation logs. */
@Tag(name = "智能体研讨会")
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/research/seminar")
public class QuantResearchSeminarController {
    private static final String PERM = "quant:research:seminar:";
    private final SeminarTaskService service;
    private final SeminarArtifactReader artifactReader;
    private final SeminarBriefReviewService reviews;
    private final ReportArtifactRepository artifacts;

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(QuantResearchSeminarController.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @SaCheckPermission(PERM + "list")
    @GetMapping("/page")
    public R<PageResult<Summary>> page(@RequestParam(required = false) String keyword,
                                                  @RequestParam(required = false) String taskCode,
                                       @RequestParam(required = false) String status,
                                       @RequestParam(defaultValue = "false") boolean deleted, PageQuery page) {
        return R.ok(service.page(page.getPageNum(), page.getPageSize(), keyword, status, deleted, taskCode));
    }

    @SaCheckPermission(PERM + "view")
    @GetMapping("/{id}")
    public R<Detail> detail(@PathVariable String id, @RequestParam(defaultValue = "false") boolean deleted) {
        return R.ok(service.get(id, deleted));
    }

    @SaCheckPermission(PERM + "create")
    @RepeatSubmit
    @SuppressRequestParameterLog
    @Log(title = "研讨任务", businessType = BusinessType.INSERT, isSaveRequestData = false, isSaveResponseData = false)
    @PostMapping
    public R<Detail> create(@RequestBody Draft draft) { return R.ok(service.create(draft)); }

    @SaCheckPermission(PERM + "edit")
    @SuppressRequestParameterLog
    @PutMapping("/{id}")
    public R<Detail> update(@PathVariable String id, @RequestBody Draft draft) { return R.ok(service.update(id, draft)); }

    @SaCheckPermission(PERM + "delete")
    @PostMapping("/{id}/delete")
    public R<Detail> delete(@PathVariable String id, @RequestBody Command command) { return R.ok(service.delete(id, command)); }

    @SaCheckPermission(PERM + "restore")
    @PostMapping("/{id}/restore")
    public R<Detail> restore(@PathVariable String id, @RequestBody Command command) { return R.ok(service.restore(id, command)); }

    @SaCheckPermission(PERM + "archive")
    @PostMapping("/{id}/archive")
    public R<Detail> archive(@PathVariable String id, @RequestBody Command command) { return R.ok(service.archive(id, command)); }

    @SaCheckPermission(PERM + "copy")
    @RepeatSubmit
    @PostMapping("/{id}/copy")
    public R<Detail> copy(@PathVariable String id, @RequestBody Command command) { return R.ok(service.copy(id, command)); }

    @SaCheckPermission(PERM + "prepare")
    @Operation(summary = "锁定输入并记录本地准备结果", description = "HTTP 200 返回持久的准备状态。READY 表示本地授权点时快照已落库，不代表已排队或获准外发。")
    @Log(title = "研讨任务", businessType = BusinessType.UPDATE, isSaveRequestData = false, isSaveResponseData = false)
    @SuppressRequestParameterLog
    @PostMapping("/{id}/prepare")
    public R<Detail> prepare(@PathVariable String id, @RequestBody Command command) { return R.ok(service.prepare(id, command)); }

    @SaCheckPermission(PERM + "dispatch")
    @PostMapping("/{id}/dispatch")
    public R<Detail> dispatch(@PathVariable String id, @RequestBody Command command) { return R.ok(service.dispatch(id, command)); }

    @SaCheckPermission(PERM + "cancel")
    @Log(title = "研讨任务", businessType = BusinessType.UPDATE, isSaveRequestData = false, isSaveResponseData = false)
    @SuppressRequestParameterLog
    @PostMapping("/{id}/cancel")
    public R<Detail> cancel(@PathVariable String id, @RequestBody Command command) { return R.ok(service.cancel(id, command)); }

    @SaCheckPermission(PERM + "create")
    @PostMapping("/resolve-symbols")
    public R<List<Resolution>> resolveSymbols(@RequestBody SymbolRequest request) { return R.ok(service.resolveSymbols(request)); }

    @SaCheckPermission(PERM + "create")
    @SuppressRequestParameterLog
    @PostMapping("/preview-screening")
    public R<List<ScreeningRow>> previewScreening(@RequestBody Draft draft) { return R.ok(service.previewScreening(draft)); }

    @SaCheckPermission(PERM + "view")
    @GetMapping("/{id}/subjects")
    public R<PageResult<Subject>> subjects(@PathVariable String id, PageQuery q) { return R.ok(service.subjects(id, q.getPageNum(), q.getPageSize())); }

    @SaCheckPermission(PERM + "view")
    @GetMapping("/{id}/snapshots")
    public R<PageResult<Snapshot>> snapshots(@PathVariable String id, PageQuery q) { return R.ok(service.snapshots(id, q.getPageNum(), q.getPageSize())); }

    @SaCheckPermission(PERM + "view")
    @GetMapping("/{id}/preparation-attempts")
    public R<PageResult<Attempt>> attempts(@PathVariable String id, PageQuery q) { return R.ok(service.attempts(id, q.getPageNum(), q.getPageSize())); }

    @SaCheckPermission(PERM + "view")
    @GetMapping("/{id}/executions")
    public R<PageResult<Execution>> executions(@PathVariable String id, PageQuery q) { return R.ok(service.executions(id, q.getPageNum(), q.getPageSize())); }

    @SaCheckPermission({PERM + "view", PERM + "artifact:view"})
    @GetMapping("/{id}/artifacts")
    public R<PageResult<Artifact>> artifacts(@PathVariable String id, PageQuery q) { return R.ok(service.artifacts(id, q.getPageNum(), q.getPageSize())); }

    @SaCheckPermission({PERM + "view", PERM + "artifact:view"})
    @GetMapping("/artifact/{artifactId}/preview")
    public ResponseEntity<R<String>> preview(@PathVariable String artifactId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(R.ok("操作成功", artifactReader.read(artifactId).text()));
    }

    @SaCheckPermission({PERM + "view", PERM + "artifact:view", PERM + "result:review"})
    @SuppressRequestParameterLog
    @PostMapping("/artifact/{artifactId}/review")
    public R<Void> review(@PathVariable String artifactId, @RequestBody ArtifactReview command) {
        reviews.review(artifactId, command);
        return R.ok();
    }

    @SaCheckPermission({PERM + "view", PERM + "artifact:download"})
    @GetMapping("/artifact/{artifactId}/download")
    public ResponseEntity<byte[]> download(@PathVariable String artifactId) {
        var file = artifactReader.download(artifactId);
        auditDownload(file);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.fileName()).build().toString())
            .header("X-Content-Type-Options", "nosniff")
            .header("X-Content-SHA256", file.sha256())
            .contentLength(file.bytes().length).body(file.bytes());
    }

    /** 模式 B 下载审计（best-effort，失败只 WARN，不影响下载）。 */
    private void auditDownload(SeminarArtifactReader.Download file) {
        try {
            Long userId = LoginHelper.getUserId();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("mode", "REVIEW");
            detail.put("actor", userId == null ? null : Long.toString(userId));
            detail.put("artifactId", Long.toString(file.artifactId()));
            detail.put("artifactVersion", file.artifactVersion());
            detail.put("sha256", file.sha256());
            detail.put("humanReviewState", file.humanReviewState());
            detail.put("result", "SUCCESS");
            artifacts.auditDownload(downloadRequestId(), userId == null ? "0" : Long.toString(userId),
                Long.toString(file.artifactId()), "SUCCESS", JSON.writeValueAsString(detail));
        } catch (RuntimeException ex) {
            LOG.warn("模式 B 下载审计写入失败（best-effort）：{}", ex.getClass().getSimpleName());
        }
    }

    /** 优先取请求头 X-Request-Id；无请求上下文时生成 ps1b- 前缀 ID。 */
    private static String downloadRequestId() {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet) {
            String header = servlet.getRequest().getHeader("X-Request-Id");
            if (header != null && !header.isBlank()) {
                return header;
            }
        }
        return "ps1b-" + String.format("%016x", java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }
}
