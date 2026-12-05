package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.research.ta.ops.TaOpsException;
import com.quantpf.research.ta.ops.TaRepairService;
import org.dromara.common.core.domain.R;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * TA-4 修复（5C）。HTTP 恒 200，错误走 {@code R.code}（与 5B 同风格）。
 */
@RestController
@RequestMapping("/api/quant/research/seminar")
public class QuantResearchSeminarTaRepairController {

    private final TaRepairService service;

    public QuantResearchSeminarTaRepairController(TaRepairService service) {
        this.service = service;
    }

    /** 修复单个标的。 */
    @SaCheckPermission("quant:research:seminar:ta:repair")
    @Log(title = "修复 TA 标的", businessType = BusinessType.UPDATE)
    @PostMapping("/ta-batches/{id}/repair")
    public R<Map<String, Object>> repair(@PathVariable long id, @RequestBody(required = false) Map<String, Object> body) {
        String tasCode = body == null ? null : (String) body.get("tasCode");
        String symbol = body == null ? null : (String) body.get("symbol");
        String action = body == null ? null : (String) body.get("action");
        if (tasCode == null || tasCode.isBlank() || symbol == null || symbol.isBlank() || action == null
            || action.isBlank()) {
            return R.fail("INVALID_PARAM");
        }
        Long anomalyId = null;
        if (body.get("anomalyId") != null) {
            try {
                anomalyId = Long.valueOf(String.valueOf(body.get("anomalyId")));
            } catch (NumberFormatException ex) {
                return R.fail("INVALID_PARAM");
            }
        }
        try {
            TaRepairService.Outcome outcome = service.repair(id, tasCode, symbol, action, anomalyId);
            if ("REJECTED".equals(outcome.status())) {
                return R.fail("ACTION_NOT_ALLOWED");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("action", outcome.action());
            result.put("status", outcome.status());
            result.put("message", outcome.message());
            result.put("taStatus", outcome.taStatus());
            return R.ok(result);
        } catch (TaRepairService.RepairRejected ex) {
            if ("INVALID_PARAM".equals(ex.reason())) {
                return R.fail("INVALID_PARAM");
            }
            return R.fail("ACTION_NOT_ALLOWED");
        } catch (TaOpsException ex) {
            return switch (ex.code()) {
                case "SYMBOL_NOT_IN_TASK" -> R.fail("SYMBOL_NOT_IN_TASK");
                case "PCODE_NOT_FOUND" -> R.fail("PCODE_NOT_FOUND");
                case "INVALID_PARAM" -> R.fail("INVALID_PARAM");
                default -> R.fail("TA_OUTBOUND_UNAVAILABLE");
            };
        }
    }
}