package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaMode;
import com.quantpf.research.reference.ResearchReferenceService;
import com.quantpf.research.reference.ResearchReferenceService.CountryOption;
import com.quantpf.research.reference.ResearchReferenceService.MarketOption;
import com.quantpf.research.reference.ResearchReferenceService.Options;
import com.quantpf.research.reference.ResearchReferenceService.ProvinceOption;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.R;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only display options; actions still require DB-authoritative validation. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/quant/research/reference")
public class QuantResearchReferenceController {
    private final ResearchReferenceService reference;

    @SaCheckPermission(value = {"quant:research:message:list", "quant:research:message:create",
        "quant:research:message:edit"}, mode = SaMode.OR)
    @GetMapping("/countries")
    public R<Options<CountryOption>> countries() {
        return R.ok(reference.countries());
    }

    @SaCheckPermission(value = {"quant:research:message:list", "quant:research:message:create",
        "quant:research:message:edit"}, mode = SaMode.OR)
    @GetMapping("/provinces")
    public R<Options<ProvinceOption>> provinces(@RequestParam String countryCode) {
        return R.ok(reference.provinces(countryCode));
    }

    @SaCheckPermission(value = {"quant:research:seminar:list", "quant:research:seminar:create",
        "quant:research:seminar:edit"}, mode = SaMode.OR)
    @GetMapping("/markets")
    public R<Options<MarketOption>> markets(@RequestParam String capabilityCode,
                                            @RequestParam(required = false) String assetClass) {
        return R.ok(reference.markets(capabilityCode, assetClass));
    }
}
