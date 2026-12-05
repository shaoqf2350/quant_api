package com.quantpf.research.analysis;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.ResearchContext;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.persistence.mapper.ResearchContextMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.*;

/** Reads only frozen original structured payload; it never scores AI explanations. */
@Component
@RequiredArgsConstructor
public class FrozenAssetAnalysis {
    private final ResearchContextMapper contextMapper;
    private final AssetResearchAnalyzer analyzer = new AssetResearchAnalyzer();

    public AssetResearchResult analyze(Long taskId, String assetType, Long instrumentId) {
        if (taskId == null) { return analyzer.analyze(assetType, Map.of()); }
        ResearchContext context = contextMapper.selectOne(new LambdaQueryWrapper<ResearchContext>()
            .eq(ResearchContext::getResearchTaskId, taskId));
        if (context == null || !cn.hutool.crypto.digest.DigestUtil.sha256Hex(context.getPayload()).equals(context.getContentHash())) {
            return analyzer.analyze(assetType, Map.of());
        }
        Map<String,Object> envelope = JSONUtil.parseObj(context.getPayload());
        Object raw = envelope.get("materials");
        Map<String,Object> combined = new LinkedHashMap<>();
        combined.put("asOf", context.getAsOfTime().toLocalDate().toString());
        if (raw instanceof Collection<?> materials) {
            for (Object material : materials) {
                if (!(material instanceof Map<?,?> item) || !(item.get("text") instanceof String text)) { continue; }
                if (!JSONUtil.isTypeJSONObject(text)) { continue; }
                Map<String,Object> source = JSONUtil.parseObj(text);
                // A document must identify its instrument; never apply one company's numbers to all subjects.
                if (instrumentId == null || !String.valueOf(instrumentId).equals(String.valueOf(source.get("instrumentId")))) { continue; }
                for (String key : List.of("stock", "commodity", "spot", "futures", "basisContract", "exposure", "dailyBars")) {
                    if (source.containsKey(key)) {
                        if (combined.containsKey(key) && !Objects.equals(combined.get(key), source.get(key))) {
                            // Conflicting provider values require another study, not last-write-wins.
                            return analyzer.analyze(assetType, Map.of());
                        }
                        combined.put(key, source.get(key));
                    }
                }
            }
        }
        return analyzer.analyze(assetType, combined);
    }
}
