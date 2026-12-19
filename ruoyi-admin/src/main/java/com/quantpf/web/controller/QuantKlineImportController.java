package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.marketdata.importdata.KlineFileImportService;
import com.quantpf.marketdata.importdata.KlineImportReport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.R;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.dromara.common.redis.annotation.RepeatSubmit;
import org.dromara.common.web.core.BaseController;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;

/**
 * 行情文件导入控制器（P10，Excel/CSV/JSON 手工导入通道）。
 *
 * <h3>为什么单独一个 Controller</h3>
 * <p>{@link QuantMarketBarController} 的 {@code /import} 是「单条 JSON 入库」，
 * 与本通道的「整文件 dry-run + 提交」是两种完全不同的交互，混在一个类里会让权限与日志语义变糊，
 * 因此按详设 §6.1「Controller 不直接写表」的分工，单独建立本类。</p>
 *
 * <h3>两步式交互（前端必须遵守）</h3>
 * <ol>
 *   <li>{@code POST /file?dryRun=true} → 只解析、不写库，返回完整报告（含 sha256）；</li>
 *   <li>人工确认后 {@code POST /file?dryRun=false&expectSha256=<上一步的值>} → 真正入库。</li>
 * </ol>
 * <p>{@code require-dry-run=true}（默认）时，第二步不带正确的 sha256 会被直接拒绝——
 * 这是防止「把没看过的文件一把写进库」的闸门。</p>
 *
 * <h3>成交额单位</h3>
 * <p>全系统统一「万元」，导入<b>不做</b>任何换算；文件里填「元」不会被自动纠正，
 * 报告中的 {@code turnoverUnit} 字段会原样回显以便前端提示使用者。</p>
 */
@Slf4j
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/market/bar/import")
public class QuantKlineImportController extends BaseController {

    private final KlineFileImportService importService;

    /** 导入模板说明（表头、必填列、允许格式、大小与行数上限、单位口径）。 */
    @SaCheckPermission("quant:kline:import")
    @Operation(summary = "查询K线导入模板说明")
    @GetMapping("/template")
    public R<Map<String, Object>> template() {
        return R.ok(importService.templateInfo());
    }

    /**
     * 上传文件并导入（默认 dry-run）。
     *
     * @param file         上传文件（csv/json/jsonl/txt/xlsx；zip/rar/xlsm/xls 一律拒绝）
     * @param sourceCode   来源编码（必填，写入 market_bar.source，如 BROKER_CSV）
     * @param timeframe    DAY / WEEK / MONTH（必填）
     * @param adjustFlag   none / qfq / hfq（必填）
     * @param encoding     UTF-8 / GBK（选填，默认 UTF-8）
     * @param delimiter    CSV 分隔符（选填，默认自动识别）
     * @param dryRun       true=只看报告不入库（默认 true，避免误提交）
     * @param expectSha256 提交时必填：与 dry-run 报告一致的 sha256
     */
    @SaCheckPermission("quant:kline:import")
    @RepeatSubmit
    @Log(title = "K线文件导入", businessType = BusinessType.INSERT)
    @Operation(summary = "上传文件导入K线（dryRun=true 只看报告不入库）")
    @PostMapping(value = "/file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<KlineImportReport> importFile(
        @RequestPart("file") MultipartFile file,
        @RequestParam String sourceCode,
        @RequestParam String timeframe,
        @RequestParam String adjustFlag,
        @RequestParam(required = false) String encoding,
        @RequestParam(required = false) String delimiter,
        @RequestParam(defaultValue = "true") boolean dryRun,
        @RequestParam(required = false) String expectSha256) {
        if (file == null || file.isEmpty()) {
            return R.fail("上传文件为空");
        }
        String fileName = file.getOriginalFilename();
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            // 只记文件名与大小，不打内容；避免把用户数据写进日志
            log.warn("读取上传文件失败 fileName={} size={} 原因={}", fileName, file.getSize(), ex.getMessage());
            throw new ServiceException("读取上传文件失败：" + ex.getMessage());
        }
        KlineFileImportService.Command cmd = new KlineFileImportService.Command(
            sourceCode, timeframe, adjustFlag, null, encoding, delimiter, dryRun, expectSha256);
        KlineImportReport report = importService.importFile(cmd, bytes, fileName);
        // 日志只记摘要与 sha256 前 12 位，不记文件内容
        log.info("文件导入请求完成 file={} mode={} 有效={} 将新增={} 实际新增={}",
            fileName, report.mode(), report.validRows(), report.toInsert(), report.inserted());
        return R.ok(report);
    }
}
