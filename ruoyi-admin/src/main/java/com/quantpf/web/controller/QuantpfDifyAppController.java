package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.hutool.core.util.IdUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.common.dify.DifyApiException;
import com.quantpf.common.dify.DifyAppResolver;
import com.quantpf.domain.bo.QuantpfDifyAppBo;
import com.quantpf.domain.entity.QuantpfDifyApp;
import com.quantpf.domain.persistence.mapper.QuantpfDifyAppMapper;
import com.quantpf.domain.vo.QuantpfDifyAppVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.R;
import org.dromara.common.core.utils.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dify 应用配置管理（设计 §4.5，7 个接口 + 二期最小对话探测）。
 *
 * <p>安全：出参永不回明文 KEY；{@code apiKeyRef} 只允许 {@code env:}/{@code file:}；
 * 日志只记 appCode / 状态码 / 耗时。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Tag(name = "Dify 应用配置", description = "Dify 应用名称/地址/密钥引用的集中管理")
@Validated
@RestController
@RequestMapping("/api/quant/dify/app")
public class QuantpfDifyAppController {

    private static final String[] FORBIDDEN_HOSTS = {"169.254.169.254", "metadata.google.internal"};

    private final QuantpfDifyAppMapper mapper;
    private final DifyAppResolver resolver;

    public QuantpfDifyAppController(QuantpfDifyAppMapper mapper, DifyAppResolver resolver) {
        this.mapper = mapper;
        this.resolver = resolver;
    }

    /** 列表（不分页，行数极少；支持按编码/名称过滤）。 */
    @SaCheckPermission("quant:dify:app:list")
    @Operation(summary = "Dify 应用列表")
    @GetMapping("/list")
    public R<List<QuantpfDifyAppVo>> list(@RequestParam(required = false) String appCode,
                                          @RequestParam(required = false) String appName) {
        LambdaQueryWrapper<QuantpfDifyApp> q = new LambdaQueryWrapper<QuantpfDifyApp>()
            .eq(QuantpfDifyApp::getDelFlag, "0")
            .like(StringUtils.isNotBlank(appCode), QuantpfDifyApp::getAppCode, appCode)
            .like(StringUtils.isNotBlank(appName), QuantpfDifyApp::getAppName, appName)
            .orderByAsc(QuantpfDifyApp::getAppCode);
        List<QuantpfDifyAppVo> rows = new ArrayList<>();
        for (QuantpfDifyApp row : mapper.selectList(q)) {
            rows.add(toVo(row));
        }
        return R.ok(rows);
    }

    /** 详情。 */
    @SaCheckPermission("quant:dify:app:query")
    @Operation(summary = "Dify 应用详情")
    @GetMapping("/{id}")
    public R<QuantpfDifyAppVo> detail(@PathVariable Long id) {
        QuantpfDifyApp row = mapper.selectById(id);
        return row == null ? R.fail(404, "配置不存在") : R.ok(toVo(row));
    }

    /** 新增。 */
    @SaCheckPermission("quant:dify:app:add")
    @Operation(summary = "新增 Dify 应用")
    @PostMapping
    public R<Long> add(@Validated @RequestBody QuantpfDifyAppBo bo) {
        String err = validate(bo);
        if (err != null) {
            return R.fail(400, err);
        }
        Long exists = mapper.selectCount(new LambdaQueryWrapper<QuantpfDifyApp>()
            .eq(QuantpfDifyApp::getAppCode, bo.getAppCode()).eq(QuantpfDifyApp::getDelFlag, "0"));
        if (exists != null && exists > 0) {
            return R.fail(400, "应用编码已存在：" + bo.getAppCode());
        }
        QuantpfDifyApp row = fromBo(bo, new QuantpfDifyApp());
        row.setPkId(IdUtil.getSnowflakeNextId());
        row.setCreateTime(LocalDateTime.now());
        row.setDelFlag("0");
        mapper.insert(row);
        resolver.evictAll();
        log.info("Dify 应用新增：appCode={}，baseUrl={}", row.getAppCode(), row.getBaseUrl());
        return R.ok(row.getPkId());
    }

    /** 修改（保存即失效缓存）。 */
    @SaCheckPermission("quant:dify:app:edit")
    @Operation(summary = "修改 Dify 应用")
    @PutMapping
    public R<Void> edit(@Validated @RequestBody QuantpfDifyAppBo bo) {
        if (bo.getPkId() == null) {
            return R.fail(400, "主键不能为空");
        }
        String err = validate(bo);
        if (err != null) {
            return R.fail(400, err);
        }
        QuantpfDifyApp exists = mapper.selectById(bo.getPkId());
        if (exists == null) {
            return R.fail(404, "配置不存在");
        }
        QuantpfDifyApp row = fromBo(bo, exists);
        row.setUpdateTime(LocalDateTime.now());
        mapper.updateById(row);
        resolver.evictAll();
        log.info("Dify 应用修改：appCode={}，enabled={}", row.getAppCode(), row.getEnabled());
        return R.ok();
    }

    /** 删除（逻辑删除 + 清缓存）。 */
    @SaCheckPermission("quant:dify:app:remove")
    @Operation(summary = "删除 Dify 应用")
    @DeleteMapping("/{ids}")
    public R<Void> remove(@PathVariable List<Long> ids) {
        for (Long id : ids) {
            QuantpfDifyApp row = new QuantpfDifyApp();
            row.setPkId(id);
            row.setDelFlag("2");
            row.setUpdateTime(LocalDateTime.now());
            mapper.updateById(row);
        }
        resolver.evictAll();
        log.info("Dify 应用删除：count={}", ids.size());
        return R.ok();
    }

    /** 连通性测试：GET {baseUrl}/info（不试跑对话）。 */
    @SaCheckPermission("quant:dify:app:test")
    @Operation(summary = "测试 Dify 应用连通性")
    @PostMapping("/{id}/test")
    public R<Map<String, Object>> test(@PathVariable Long id) {
        QuantpfDifyApp row = mapper.selectById(id);
        if (row == null) {
            return R.fail(404, "配置不存在");
        }
        if (!"Y".equalsIgnoreCase(row.getEnabled())) {
            return R.fail(400, "APP_NOT_CONFIGURED: " + row.getAppCode() + "（已停用）");
        }
        return R.ok(probe(row, false));
    }

    /** 二期：最小对话探测（ping，max_tokens=8），能发现"模型 KEY 失效"这类问题。 */
    @SaCheckPermission("quant:dify:app:test")
    @Operation(summary = "最小对话探测（ping）")
    @PostMapping("/{id}/probe-chat")
    public R<Map<String, Object>> probeChat(@PathVariable Long id) {
        QuantpfDifyApp row = mapper.selectById(id);
        if (row == null) {
            return R.fail(404, "配置不存在");
        }
        if (!"Y".equalsIgnoreCase(row.getEnabled())) {
            return R.fail(400, "APP_NOT_CONFIGURED: " + row.getAppCode() + "（已停用）");
        }
        return R.ok(probe(row, true));
    }

    /** 手动刷新缓存（改 env 值后使用）。 */
    @SaCheckPermission("quant:dify:app:refresh")
    @Operation(summary = "刷新 Dify 应用缓存")
    @PostMapping("/refresh-cache")
    public R<Void> refreshCache() {
        resolver.evictAll();
        return R.ok();
    }

    // ------------------------------------------------------------------ 内部

    private Map<String, Object> probe(QuantpfDifyApp row, boolean chat) {
        return chat ? probeChatStream(row) : probeInfo(row);
    }

    /** 轻量探测：只打 /info，验证「地址 + KEY」一层，不消耗模型 token。 */
    private Map<String, Object> probeInfo(QuantpfDifyApp row) {
        Map<String, Object> out = new LinkedHashMap<>();
        long start = System.currentTimeMillis();
        try {
            String url = (row.getBaseUrl().endsWith("/")
                ? row.getBaseUrl().substring(0, row.getBaseUrl().length() - 1) : row.getBaseUrl()) + "/info";
            String apiKey = resolver.resolve(row.getAppCode()).apiKey();
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(row.getTimeoutMs() == null ? 30000 : row.getTimeoutMs()))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .GET().build();
            HttpResponse<String> resp = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5)).build()
                .send(req, HttpResponse.BodyHandlers.ofString());
            long cost = System.currentTimeMillis() - start;
            out.put("ok", resp.statusCode() == 200);
            out.put("httpStatus", resp.statusCode());
            out.put("latencyMs", cost);
            out.put("name", row.getAppName());
            out.put("mode", row.getAppMode());
            out.put("replyPreview", preview(resp.body()));
            out.put("errorCode", resp.statusCode() == 200 ? null : "HTTP_" + resp.statusCode());
            saveProbe(row, resp.statusCode() == 200, "HTTP " + resp.statusCode() + " " + cost + "ms");
            return out;
        } catch (DifyApiException ex) {
            long cost = System.currentTimeMillis() - start;
            out.put("ok", false);
            out.put("httpStatus", 0);
            out.put("latencyMs", cost);
            out.put("name", row.getAppName());
            out.put("mode", row.getAppMode());
            out.put("errorCode", "APP_NOT_CONFIGURED");
            out.put("message", ex.getMessage());
            saveProbe(row, false, "APP_NOT_CONFIGURED");
            return out;
        } catch (Exception ex) {
            long cost = System.currentTimeMillis() - start;
            out.put("ok", false);
            out.put("httpStatus", 0);
            out.put("latencyMs", cost);
            out.put("errorCode", ex.getClass().getSimpleName());
            saveProbe(row, false, ex.getClass().getSimpleName());
            return out;
        }
    }

    /**
     * 对话探测：agent-chat / chat / advanced-chat 只接受 {@code response_mode=streaming}
     * （传 blocking 会被 Dify 以 400 拒绝，原文 {@code Agent Chat App does not support blocking mode}），
     * 因此统一走 SSE，取 {@code answer} 拼成回执摘要。
     *
     * <p>workflow / completion 类应用没有对话端点（必填 inputs 由业务决定），
     * 对话探测对其无意义，降级为 {@code /info} 检查并在 note 里说明，避免误判为故障。</p>
     */
    private Map<String, Object> probeChatStream(QuantpfDifyApp row) {
        Map<String, Object> out = new LinkedHashMap<>();
        long start = System.currentTimeMillis();
        long timeout = row.getTimeoutMs() == null ? 30000L : row.getTimeoutMs();
        String mode = StringUtils.isBlank(row.getAppMode()) ? "agent-chat" : row.getAppMode().trim();
        if ("workflow".equalsIgnoreCase(mode) || "completion".equalsIgnoreCase(mode)) {
            Map<String, Object> info = probeInfo(row);
            info.put("replyPreview", null);
            info.put("note", "工作流/文本生成应用无对话端点，已降级为 /info 检查（HTTP 200 即通过）");
            return info;
        }
        try {
            String base = row.getBaseUrl().endsWith("/")
                ? row.getBaseUrl().substring(0, row.getBaseUrl().length() - 1) : row.getBaseUrl();
            String url = base + "/chat-messages";
            String body = "{\"inputs\":{},\"query\":\"ping\",\"response_mode\":\"streaming\",\"user\":\"qpf-probe\"}";
            String apiKey = resolver.resolve(row.getAppCode()).apiKey();
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(timeout))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            HttpResponse<String> resp = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5)).build()
                .send(req, HttpResponse.BodyHandlers.ofString());
            int status = resp.statusCode();
            String answer = "";
            String errMsg = null;
            if (status == 200) {
                for (String line : resp.body().split("\n")) {
                    if (!line.startsWith("data:")) {
                        continue;
                    }
                    String payload = line.substring(5).trim();
                    if (payload.isEmpty() || "[DONE]".equals(payload)) {
                        continue;
                    }
                    try {
                        cn.hutool.json.JSONObject ev = JSONUtil.parseObj(payload);
                        String evt = ev.getStr("event", "");
                        if ("error".equals(evt)) {
                            errMsg = ev.getStr("message", "DIFY_EVENT_ERROR");
                            break;
                        }
                        String chunk = ev.getStr("answer");
                        if (chunk != null) {
                            answer = answer + chunk;
                        }
                        if ("message_end".equals(evt)) {
                            break;
                        }
                    } catch (RuntimeException ignore) {
                        // 非 JSON 的 data 行（如 ping 保活）直接跳过
                    }
                }
            } else {
                errMsg = "HTTP " + status + " " + truncate(resp.body(), 150);
            }
            long cost = System.currentTimeMillis() - start;
            boolean ok = status == 200 && errMsg == null;
            out.put("ok", ok);
            out.put("httpStatus", status);
            out.put("latencyMs", cost);
            out.put("name", row.getAppName());
            out.put("mode", row.getAppMode());
            out.put("replyPreview", answer.isEmpty() ? null : truncate(cleanAnswer(answer), 60));
            out.put("errorCode", ok ? null : (status == 200 ? "DIFY_EVENT_ERROR" : "HTTP_" + status));
            if (!ok) {
                out.put("message", errMsg);
            }
            saveProbe(row, ok, ok ? "PONG " + truncate(cleanAnswer(answer), 24) + " " + cost + "ms" : errMsg);
            return out;
        } catch (DifyApiException ex) {
            out.put("ok", false);
            out.put("httpStatus", 0);
            out.put("latencyMs", System.currentTimeMillis() - start);
            out.put("name", row.getAppName());
            out.put("mode", row.getAppMode());
            out.put("errorCode", "APP_NOT_CONFIGURED");
            out.put("message", ex.getMessage());
            saveProbe(row, false, "APP_NOT_CONFIGURED");
            return out;
        } catch (Exception ex) {
            out.put("ok", false);
            out.put("httpStatus", 0);
            out.put("latencyMs", System.currentTimeMillis() - start);
            out.put("errorCode", ex.getClass().getSimpleName());
            out.put("message", String.valueOf(ex.getMessage()));
            saveProbe(row, false, ex.getClass().getSimpleName());
            return out;
        }
    }

    private void saveProbe(QuantpfDifyApp row, boolean ok, String message) {
        try {
            QuantpfDifyApp upd = new QuantpfDifyApp();
            upd.setPkId(row.getPkId());
            upd.setLastProbeAt(LocalDateTime.now());
            upd.setLastProbeStatus(ok ? "OK" : "FAIL");
            upd.setLastProbeMessage(message == null ? null : message.substring(0, Math.min(250, message.length())));
            mapper.updateById(upd);
        } catch (RuntimeException ex) {
            log.warn("写自检结果失败：appCode={}，error={}", row.getAppCode(), ex.getClass().getSimpleName());
        }
    }

    private static String preview(String body) {
        if (body == null) {
            return null;
        }
        String s = body.replaceAll("\\s+", " ");
        return s.length() <= 32 ? s : s.substring(0, 32);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() <= max ? one : one.substring(0, max);
    }

    /** 去掉推理模型输出的 {@code <think>…</think>} 段，只留可见回复。 */
    private static String cleanAnswer(String s) {
        if (s == null) {
            return null;
        }
        return s.replaceAll("(?is)<think>.*?</think>", "").replaceAll("(?is)<think>.*", "").trim();
    }

    private String validate(QuantpfDifyAppBo bo) {
        String url = bo.getBaseUrl() == null ? "" : bo.getBaseUrl().trim().toLowerCase();
        if (url.startsWith("file:") || url.startsWith("gopher:") || url.startsWith("ftp:")) {
            return "服务地址只允许 http/https";
        }
        for (String bad : FORBIDDEN_HOSTS) {
            if (url.contains(bad)) {
                return "服务地址不允许指向元数据地址";
            }
        }
        return null;
    }

    private QuantpfDifyApp fromBo(QuantpfDifyAppBo bo, QuantpfDifyApp row) {
        row.setAppCode(bo.getAppCode());
        row.setAppName(bo.getAppName());
        row.setAppMode(bo.getAppMode());
        row.setBaseUrl(bo.getBaseUrl());
        row.setApiKeyRef(bo.getApiKeyRef());
        row.setApiKeyHint(bo.getApiKeyHint());
        row.setEnabled(bo.getEnabled() == null ? "Y" : bo.getEnabled());
        row.setTimeoutMs(bo.getTimeoutMs() == null ? 30000 : bo.getTimeoutMs());
        row.setUsageScope(bo.getUsageScope() == null ? "QPF" : bo.getUsageScope());
        row.setDirection(bo.getDirection() == null ? "OUT" : bo.getDirection());
        row.setRemark(bo.getRemark());
        return row;
    }

    private QuantpfDifyAppVo toVo(QuantpfDifyApp row) {
        QuantpfDifyAppVo vo = new QuantpfDifyAppVo();
        vo.setPkId(row.getPkId());
        vo.setAppCode(row.getAppCode());
        vo.setAppName(row.getAppName());
        vo.setAppMode(row.getAppMode());
        vo.setBaseUrl(row.getBaseUrl());
        vo.setApiKeyRef(row.getApiKeyRef());
        vo.setApiKeyHint(row.getApiKeyHint());
        vo.setEnabled(row.getEnabled());
        vo.setTimeoutMs(row.getTimeoutMs());
        vo.setUsageScope(row.getUsageScope());
        vo.setDirection(row.getDirection());
        vo.setLastProbeAt(row.getLastProbeAt());
        vo.setLastProbeStatus(row.getLastProbeStatus());
        vo.setLastProbeMessage(row.getLastProbeMessage());
        vo.setRemark(row.getRemark());
        vo.setCreateTime(row.getCreateTime());
        vo.setUpdateTime(row.getUpdateTime());
        vo.setUpdateBy(row.getUpdateBy());
        return vo;
    }
}
