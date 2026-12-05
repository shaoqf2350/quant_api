package com.quantpf.research.validation;

import cn.hutool.core.util.StrUtil;
import com.quantpf.domain.entity.DataRawSnapshot;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 引用安全门禁：引用必须属于任务冻结材料范围，且能唯一定位到指定内容版本。
 * 快照仅保存原文路径，不能把模型声称的 quote/支持关系当成已验证事实。
 */
@Component
@RequiredArgsConstructor
public class CitationValidator implements DraftValidator {

    public static final String ATTR_MATERIALS = "resolvedMaterials";
    public static final String ATTR_REFS = "materialRefs";

    private final MaterialRefResolver materialRefResolver;

    @Override
    public int getOrder() {
        return 20;
    }

    @Override
    public String code() {
        return "SOURCE_UNRESOLVED";
    }

    @Override
    public DraftValidationResult validate(DraftValidationContext ctx) {
        List<String> refs = materialRefResolver.collectRefs(ctx);
        ctx.putAttribute(ATTR_REFS, refs);
        ctx.putAttribute(ATTR_MATERIALS, Map.of());
        if (refs.isEmpty()) {
            return blocked("未提供可追溯材料引用");
        }
        List<String> allowedRefs = materialRefResolver.allowedRefs(ctx);
        if (allowedRefs.isEmpty()) {
            return blocked("任务未冻结允许使用的材料范围");
        }
        Map<String, DataRawSnapshot> allowed = materialRefResolver.resolve(allowedRefs);
        if (allowedRefs.stream().anyMatch(ref -> !allowed.containsKey(ref))) {
            return blocked("任务允许材料无法唯一解析，不能确认引用范围及版本");
        }
        Set<Long> allowedIds = allowed.values().stream().map(DataRawSnapshot::getPkId)
            .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<String, DataRawSnapshot> resolved = materialRefResolver.resolve(refs);
        for (String ref : refs) {
            DataRawSnapshot snapshot = resolved.get(ref);
            if (snapshot == null) {
                return blocked("材料引用无法唯一解析：" + ref);
            }
            if (snapshot.getPkId() == null || !allowedIds.contains(snapshot.getPkId())) {
                return blocked("材料引用超出任务允许范围：" + ref);
            }
        }
        ctx.putAttribute(ATTR_MATERIALS, resolved);
        List<Map<String, Object>> evidence = materialRefResolver.collectEvidence(ctx);
        if (evidence.isEmpty()) {
            return blocked("未提供可核验的引文条目");
        }
        for (Map<String, Object> item : evidence) {
            List<String> itemRefs = materialRefResolver.refsOf(item);
            if (itemRefs.isEmpty()) {
                return blocked("引文/事实候选缺少独立材料引用，不能借用其他条目的引用");
            }
            String quote = JsonSafe.str(item, "quoteText");
            if (quote == null) {
                quote = JsonSafe.str(item, "quote");
            }
            if (quote == null) {
                return blocked("引用未附原文片段，无法核验真实性");
            }
            String hash = JsonSafe.str(item, "contentHash");
            if (hash == null) {
                return blocked("引用未指定 contentHash 内容版本");
            }
            for (String ref : itemRefs) {
                DataRawSnapshot snapshot = resolved.get(ref);
                if (snapshot == null || StrUtil.isBlank(snapshot.getContentHash())
                    || !hash.equals(snapshot.getContentHash())) {
                    return blocked("引用内容版本与任务材料不一致：" + ref);
                }
                if (StrUtil.isBlank(snapshot.getRawContent())
                    || !cn.hutool.crypto.digest.DigestUtil.sha256Hex(snapshot.getRawContent()).equalsIgnoreCase(hash)
                    || !snapshot.getRawContent().contains(quote)) {
                    return blocked("原文无法定位引文或内容完整性失败：" + ref);
                }
            }
        }
        // Literal citation integrity only. Semantic support remains PENDING_VERIFICATION for human review.
        return DraftValidationResult.ok("冻结材料范围、哈希及原文引文匹配；主张仍须人工核验，不自动确认事实");
    }

    private DraftValidationResult blocked(String reason) {
        return DraftValidationResult.fail(code(), reason + "；待人工核验，禁止自动升级事实或研究结论");
    }
}
