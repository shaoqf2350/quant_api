package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.research.context.AuthorizedMaterialImportService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.R;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDateTime;

/** Privileged import of authorized source material; ordinary news users remain read-only. */
@RestController
@RequestMapping("/api/quant/data/snapshot")
@RequiredArgsConstructor
public class QuantResearchMaterialImportController {
    private final AuthorizedMaterialImportService importService;
    public record ImportRequest(@NotNull Long sourceId, @NotBlank @Size(max=128) String externalId,
        @NotNull LocalDateTime publishedAt, @NotNull LocalDateTime availableAt,
        @NotBlank @Size(max=120000) String rawContent,
        @NotBlank @Size(max=500) String authorizationBasis,
        @NotBlank @Size(max=500) String reviewReason) { }

    @PostMapping("/import-authorized")
    @SaCheckPermission("quant:data:resolve")
    @Log(title="授权研究材料导入", businessType=BusinessType.INSERT)
    public R<Long> importAuthorized(@Valid @RequestBody ImportRequest request) {
        return R.ok(importService.importOriginal(request.sourceId(),request.externalId(),request.publishedAt(),
            request.availableAt(),request.rawContent(),request.authorizationBasis(),request.reviewReason()));
    }
}
