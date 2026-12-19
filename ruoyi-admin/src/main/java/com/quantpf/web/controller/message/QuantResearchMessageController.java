package com.quantpf.web.controller.message;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.domain.research.message.ResearchMessageModels.AuthenticityReview;
import com.quantpf.domain.research.message.ResearchMessageModels.Receipt;
import com.quantpf.domain.research.message.ResearchMessageModels.Command;
import com.quantpf.domain.research.message.ResearchMessageModels.Option;
import com.quantpf.domain.research.message.ResearchMessageModels.Row;
import com.quantpf.domain.research.message.ResearchMessageModels.Query;
import com.quantpf.domain.research.message.ResearchMessageModels.Draft;
import com.quantpf.domain.research.message.ResearchMessageModels.Version;
import com.quantpf.domain.research.message.ResearchMessageModels;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.dromara.common.redis.annotation.RepeatSubmit;
import org.dromara.common.web.interceptor.SuppressRequestParameterLog;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Tag(name = "消息中心")
@Validated
@RestController
@RequiredArgsConstructor
@RequestMapping(ResearchMessageService.API)
public class QuantResearchMessageController {
    static final String PREFIX = "quant:research:message:";
    private final ResearchMessageService messages;
    private final com.quantpf.research.context.ResearchContextCredentialService credentials;
    private final com.quantpf.research.message.cninfo.CninfoPilotProperties pilot;
    private final org.springframework.core.env.Environment springEnvironment;
    private final ResearchMessageOss oss;

    @SaCheckPermission(PREFIX + "list")
    @GetMapping("/dictionary")
    public R<Map<String,List<Option>>> dictionary() { return R.ok(ResearchMessageModels.dictionaries()); }

    @SaCheckPermission(PREFIX + "list")
    @Operation(summary = "分页查询已发布消息；management=true 启用管理工作视图")
    @GetMapping("/page")
    public R<PageResult<Row>> page(@Valid @ModelAttribute Query query) { return R.ok(messages.page(query)); }

    @SaCheckPermission(PREFIX + "view")
    @GetMapping("/{id}")
    public R<Map<String,Object>> detail(@PathVariable String id, @RequestParam(defaultValue = "false") boolean management) {
        return R.ok(messages.detail(id(id), management));
    }

    @SaCheckPermission(PREFIX + "create")
    @RepeatSubmit
    @SuppressRequestParameterLog
    @Log(title = "消息草稿新增", businessType = BusinessType.INSERT, isSaveRequestData = false, isSaveResponseData = false)
    @PostMapping
    public R<Receipt> create(@Valid @RequestBody Draft draft) { return R.ok(messages.create(draft)); }

    @SaCheckPermission(PREFIX + "edit")
    @SuppressRequestParameterLog
    @Log(title = "消息草稿修订", businessType = BusinessType.UPDATE, isSaveRequestData = false, isSaveResponseData = false)
    @PutMapping("/{id}")
    public R<Receipt> edit(@PathVariable String id, @Valid @RequestBody Draft draft) { return R.ok(messages.edit(id(id), draft)); }

    @SaCheckPermission(PREFIX + "edit")
    @SuppressRequestParameterLog
    @Log(title = "人工可信度评分", businessType = BusinessType.UPDATE, isSaveRequestData = false, isSaveResponseData = false)
    @PostMapping("/{id}/authenticity-review")
    public R<Receipt> authenticityReview(@PathVariable String id, @Valid @RequestBody AuthenticityReview command) {
        return R.ok(messages.reviewAuthenticity(id(id), command));
    }

    @SaCheckPermission(PREFIX + "publish")
    @SuppressRequestParameterLog
    @PostMapping("/{id}/publish")
    public R<Receipt> publish(@PathVariable String id, @Valid @RequestBody Command command) { return R.ok(messages.publish(id(id), command)); }

    @SaCheckPermission(PREFIX + "withdraw")
    @SuppressRequestParameterLog
    @PostMapping("/{id}/withdraw")
    public R<Receipt> withdraw(@PathVariable String id, @Valid @RequestBody Command command) { return R.ok(messages.withdraw(id(id), command)); }

    @SaCheckPermission(PREFIX + "delete")
    @SuppressRequestParameterLog
    @PostMapping("/{id}/delete")
    public R<Receipt> delete(@PathVariable String id, @Valid @RequestBody Command command) { return R.ok(messages.delete(id(id), command)); }

    /** 联调专用：管理员手动签发研讨取数凭证（默认关闭；仅 egress 开关打开且密钥已配置时可用）。 */
    @cn.dev33.satoken.annotation.SaCheckPermission(PREFIX + "edit")
    @org.springframework.web.bind.annotation.PostMapping("/seminar-context")
    public R<java.util.Map<String, Object>> issueSeminarContext(
            @org.springframework.web.bind.annotation.RequestBody IssueContextRequest body) {
        if (pilot == null || !pilot.isResearchEgressEnabled()) {
            throw new org.dromara.common.core.exception.ServiceException(
                "研究外发开关关闭，不能签发凭证", 40911);
        }
        if (!credentials.enabled()) {
            throw new org.dromara.common.core.exception.ServiceException(
                "凭证密钥未配置（QPF_RESEARCH_CONTEXT_SECRET）", 40912);
        }
        var issued = credentials.issue(body.pCode(), body.grantId(),
            body.environment() == null
                ? springEnvironment.getProperty("quantpf.research.seminar.gateway.environment", "TEST")
                : body.environment(),
            body.asOf(), body.analysisDate());
        return R.ok(java.util.Map.of(
            "header", com.quantpf.research.data.spi.ResearchContext.HEADER,
            "token", issued.token(),
            "expiresAt", issued.expiresAt().toString(),
            "tokenLength", issued.token().length()));
    }

    /** 手动签发入参。 */
    public record IssueContextRequest(String pCode, String grantId, String environment,
                                      String asOf, String analysisDate) {
    }
    @SaCheckPermission(PREFIX + "view")
    @GetMapping("/{id}/versions")
    public R<PageResult<Version>> versions(@PathVariable String id, @RequestParam(defaultValue = "1") int pageNum,
                                           @RequestParam(defaultValue = "20") int pageSize) {
        return R.ok(messages.versions(id(id), pageNum, pageSize));
    }

    @SaCheckPermission(PREFIX + "view")
    @GetMapping("/{id}/versions/{versionNo}")
    public R<Map<String,Object>> version(@PathVariable String id, @PathVariable int versionNo) {
        return R.ok(messages.version(id(id), versionNo));
    }

    @SaCheckPermission(PREFIX + "view")
    @SuppressRequestParameterLog
    @GetMapping("/{id}/versions/{versionNo}/download")
    public ResponseEntity<byte[]> download(@PathVariable String id, @PathVariable int versionNo) {
        return oss.download(messages.authorizeDownload(id(id), versionNo));
    }

    private static long id(String raw) { return ResearchMessageService.parseId(raw, false); }
}
