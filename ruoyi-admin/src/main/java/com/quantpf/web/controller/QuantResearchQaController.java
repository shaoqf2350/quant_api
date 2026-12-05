package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaMode;
import com.quantpf.common.dify.DifyApiException;
import com.quantpf.common.dify.DifyChatChunk;
import com.quantpf.domain.bo.QaAskBo;
import com.quantpf.domain.vo.ResearchQaLogVo;
import com.quantpf.research.qa.IResearchQaService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.R;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

import java.util.List;

/**
 * 研究问答（模块二《详设_2 代码落地指导文档》§2.2/§2.7 场景 21-22：/api/quant/research/qa/**）。
 *
 * <p>SSE 流式问答统一入口（现有 AiChatDialog 迁移目标，复刻 {@code DifyAppController#chatStream}
 * 的分片协议：answer 增量 / done 结束（回填 conversationId）/ error 异常）。服务层完成
 * 意图识别 → 权限过滤结构化查询 → qa_log(PENDING) 落库 → Dify 组织回答 → 引用一致性校验回写；
 * 无候选时回答明确"当前没有满足门禁的机会"，不虚构机会；引用越界答案降级"待补充"。
 * 权限码按 V1_20_0 种子 qa:ask/view。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Tag(name = "研究问答", description = "自然语言研究问答（SSE 流式，证据引用受授权约束）")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/research/qa")
public class QuantResearchQaController {

    /** SSE 连接超时（毫秒），覆盖 Dify 长流（与 DifyAppController 一致） */
    private static final long SSE_TIMEOUT_MS = 300_000L;

    private final IResearchQaService researchQaService;

    /**
     * 发起研究问答（SSE 流式）。请求体：{@code {"question":"...","conversationId":"..."}}（会话ID可空=新会话）。
     */
    @SaCheckPermission("quant:research:qa:ask")
    @Operation(summary = "研究问答（SSE 流式）")
    @PostMapping(value = "/ask", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter ask(@Validated @RequestBody QaAskBo bo, HttpServletResponse response) {
        prepareSseResponse(response);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        Disposable subscription = researchQaService.ask(bo)
            .subscribe(
                chunk -> send(emitter, chunk),
                error -> sendErrorAndComplete(emitter, error),
                emitter::complete
            );
        // 客户端断开 / 超时 / 异常时取消上游订阅，避免资源泄漏
        emitter.onCompletion(subscription::dispose);
        emitter.onTimeout(subscription::dispose);
        emitter.onError(e -> subscription.dispose());
        return emitter;
    }

    /**
     * 查询会话问答历史（按提问时间正序；FAILED 回答由前端降级"待补充"展示）。
     */
    @SaCheckPermission(value = {"quant:research:qa:view", "quant:research:qa:ask"}, mode = SaMode.OR)
    @Operation(summary = "查询会话问答历史")
    @GetMapping("/history")
    public R<List<ResearchQaLogVo>> history(@RequestParam String conversationId) {
        return R.ok(researchQaService.history(conversationId));
    }

    private void send(SseEmitter emitter, DifyChatChunk chunk) {
        try {
            emitter.send(chunk);
        } catch (Exception e) {
            // 客户端可能已断开
            emitter.completeWithError(e);
        }
    }

    private void sendErrorAndComplete(SseEmitter emitter, Throwable error) {
        String message = error instanceof DifyApiException ? error.getMessage() : "研究问答失败：" + error.getMessage();
        log.warn("研究问答流式异常: {}", message);
        try {
            emitter.send(DifyChatChunk.error(message));
        } catch (Exception ignored) {
            // 客户端已断开，忽略
        } finally {
            emitter.complete();
        }
    }

    private void prepareSseResponse(HttpServletResponse response) {
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
    }
}
