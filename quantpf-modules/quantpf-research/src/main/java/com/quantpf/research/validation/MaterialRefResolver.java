package com.quantpf.research.validation;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.DataRawSnapshot;
import com.quantpf.domain.persistence.mapper.DataRawSnapshotMapper;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 材料引用解析器；外部ID可能跨来源/版本重复，歧义引用必须拒绝而非任选一条。 */
@Component
@RequiredArgsConstructor
class MaterialRefResolver {

    static final int BATCH_SIZE = 600;
    private static final String[] REF_KEYS = {"materialId", "materialRef", "sourceRef", "snapshotId"};
    private final DataRawSnapshotMapper snapshotMapper;

    List<String> collectRefs(DraftValidationContext ctx) {
        Set<String> refs = new LinkedHashSet<>();
        for (Map<String, Object> item : collectEvidence(ctx)) {
            refs.addAll(refsOf(item));
        }
        return new ArrayList<>(refs);
    }

    /** 只接受服务端任务记录的材料范围，绝不使用模型输出的 materialIds/allowedMaterials。 */
    List<String> allowedRefs(DraftValidationContext ctx) {
        String ids = ctx.getTask().getMaterialIds();
        if (StrUtil.isBlank(ids)) {
            return List.of();
        }
        Set<String> refs = new LinkedHashSet<>();
        for (String ref : ids.split(",")) {
            if (StrUtil.isNotBlank(ref)) {
                refs.add(ref.trim());
            }
        }
        return new ArrayList<>(refs);
    }

    List<Map<String, Object>> collectEvidence(DraftValidationContext ctx) {
        List<Map<String, Object>> items = new ArrayList<>();
        collectItems(ctx.getOutputs().get("citations"), items);
        collectItems(ctx.getOutputs().get("factCandidates"), items);
        if (ctx.getDraft() != null) {
            collectItems(ctx.getDraft().getCitations(), items);
            collectItems(ctx.getDraft().getFactCandidates(), items);
        }
        return items;
    }

    List<String> refsOf(Map<String, Object> item) {
        Set<String> refs = new LinkedHashSet<>();
        for (String key : REF_KEYS) {
            Object value = item.get(key);
            // 拒绝把对象/数组序列化成看似合法的引用。
            if (value instanceof String || value instanceof Number) {
                String ref = String.valueOf(value).trim();
                if (!ref.isEmpty()) {
                    refs.add(ref);
                }
            }
        }
        return new ArrayList<>(refs);
    }

    Map<String, DataRawSnapshot> resolve(Collection<String> refs) {
        Map<String, DataRawSnapshot> resolved = new LinkedHashMap<>();
        if (refs == null || refs.isEmpty()) {
            return resolved;
        }
        List<Long> numericIds = new ArrayList<>();
        List<String> stringRefs = new ArrayList<>();
        Map<Long, List<String>> numericAliases = new LinkedHashMap<>();
        for (String ref : refs) {
            if (StrUtil.isBlank(ref)) {
                continue;
            }
            Long id = JsonSafe.toLong(ref);
            if (id != null) {
                numericIds.add(id);
                numericAliases.computeIfAbsent(id, ignored -> new ArrayList<>()).add(ref);
            } else {
                stringRefs.add(ref);
            }
        }
        for (List<Long> batch : partition(numericIds, BATCH_SIZE)) {
            List<DataRawSnapshot> found = snapshotMapper.selectBatchIds(batch);
            if (found != null) {
                for (DataRawSnapshot snapshot : found) {
                    if (snapshot != null && numericAliases.containsKey(snapshot.getPkId())) {
                        for (String alias : numericAliases.get(snapshot.getPkId())) {
                            resolved.put(alias, snapshot);
                        }
                    }
                }
            }
        }
        Set<String> ambiguous = new LinkedHashSet<>();
        for (List<String> batch : partition(stringRefs, BATCH_SIZE)) {
            List<DataRawSnapshot> found = snapshotMapper.selectList(new LambdaQueryWrapper<DataRawSnapshot>()
                .in(DataRawSnapshot::getSnapshotId, batch).or().in(DataRawSnapshot::getExternalId, batch));
            if (found == null) {
                continue;
            }
            for (DataRawSnapshot snapshot : found) {
                if (snapshot == null || snapshot.getPkId() == null) {
                    continue;
                }
                for (String ref : batch) {
                    if (ref.equals(snapshot.getSnapshotId()) || ref.equals(snapshot.getExternalId())) {
                        DataRawSnapshot previous = resolved.putIfAbsent(ref, snapshot);
                        if (previous != null && !Objects.equals(previous.getPkId(), snapshot.getPkId())) {
                            ambiguous.add(ref);
                        }
                    }
                }
            }
        }
        ambiguous.forEach(resolved::remove);
        return resolved;
    }

    private void collectItems(Object value, List<Map<String, Object>> items) {
        List<Map<String, Object>> list = JsonSafe.listOfMaps(value);
        if (!list.isEmpty()) {
            items.addAll(list);
        } else {
            Map<String, Object> item = JsonSafe.mapOf(value);
            if (item != null && !item.isEmpty()) {
                items.add(item);
            }
        }
    }

    static <T> List<List<T>> partition(List<T> list, int size) {
        if (size <= 0) {
            throw new IllegalArgumentException("批次大小必须大于零");
        }
        List<List<T>> parts = new ArrayList<>();
        if (list != null) {
            for (int i = 0; i < list.size(); i += size) {
                parts.add(list.subList(i, Math.min(i + size, list.size())));
            }
        }
        return parts;
    }
}
