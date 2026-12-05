package com.quantpf.research.context;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.crypto.digest.DigestUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.*;
import com.quantpf.domain.persistence.mapper.*;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.stereotype.Component;
import org.springframework.dao.DuplicateKeyException;
import java.time.LocalDateTime;
import java.util.*;

/** Server-authoritative context; never dereferences URLs or arbitrary local paths from source data. */
@Component
@RequiredArgsConstructor
public class ResearchContextProvider {
    private static final int MAX_MATERIALS = 20;
    private static final int MAX_CONTENT_CHARS = 120_000;
    private final DataRawSnapshotMapper snapshotMapper;
    private final DataSourceMapper sourceMapper;
    private final QuantFeatureSnapshotMapper featureMapper;
    private final InstrumentMapper instrumentMapper;
    private final ResearchContextMapper contextMapper;
    private final Snowflake snowflake;

    public Map<String,Object> freeze(ResearchTask task) {
        ResearchContext previous = contextMapper.selectOne(new LambdaQueryWrapper<ResearchContext>()
            .eq(ResearchContext::getResearchTaskId, task.getPkId()));
        if (previous != null) {
            Map<String,Object> frozen = decode(previous);
            Object rawMaterials = frozen.get("materials");
            if (!(rawMaterials instanceof Collection<?> materials)) { throw new ServiceException("冻结材料清单损坏"); }
            for (Object item : materials) {
                if (!(item instanceof Map<?,?> material)) { throw new ServiceException("冻结材料清单损坏"); }
                DataRawSnapshot current = resolve(String.valueOf(material.get("materialId")));
                if (!usable(current, task.getAsOfTime()) || !Objects.equals(current.getContentHash(), material.get("contentHash"))) {
                    throw new ServiceException("原材料授权已变化或版本不再一致，请重新研究");
                }
            }
            return frozen;
        }
        Map<String,Object> context = assemble(task);
        String payload = JSONUtil.toJsonStr(context);
        ResearchContext record = new ResearchContext();
        record.setPkId(snowflake.nextId()); record.setResearchTaskId(task.getPkId());
        record.setAsOfTime(task.getAsOfTime()); record.setPayload(payload);
        record.setContentHash(DigestUtil.sha256Hex(payload)); record.setCreateBy(task.getCreateBy());
        try { contextMapper.insert(record); }
        catch (DuplicateKeyException e) {
            ResearchContext existing = contextMapper.selectOne(new LambdaQueryWrapper<ResearchContext>()
                .eq(ResearchContext::getResearchTaskId, task.getPkId()));
            if (existing == null) { throw e; }
            return decode(existing);
        }
        return context;
    }

    /** Only facts available at task creation; missing data stays missing, not synthesized by a model. */
    public Map<String,Object> assemble(ResearchTask task) {
        if (task.getAsOfTime() == null) { throw new ServiceException("研究时点缺失"); }
        List<String> refs = refs(task.getMaterialIds());
        if (refs.size() > MAX_MATERIALS) { throw new ServiceException("研究材料超过20份，请缩小研究范围"); }
        List<Map<String,Object>> materials = new ArrayList<>();
        int total = 0;
        for (String ref : refs) {
            DataRawSnapshot source = resolve(ref);
            if (source == null || !usable(source, task.getAsOfTime())) {
                throw new ServiceException("材料授权、来源或点时资格未就绪：" + ref);
            }
            if (source.getRawContent() == null || source.getRawContent().isBlank()) {
                throw new ServiceException("材料缺少授权原文，请先由数据管理补采：" + ref);
            }
            if (!DigestUtil.sha256Hex(source.getRawContent()).equalsIgnoreCase(source.getContentHash())) {
                throw new ServiceException("原文与快照哈希不一致，请修复数据来源：" + ref);
            }
            total += source.getRawContent().length();
            if (total > MAX_CONTENT_CHARS) { throw new ServiceException("研究材料超过上下文预算，请拆分任务；原文未被截断"); }
            Map<String,Object> item = new LinkedHashMap<>();
            item.put("materialId", source.getPkId()); item.put("snapshotId", source.getSnapshotId());
            item.put("contentHash", source.getContentHash()); item.put("sourceId", source.getSourceId());
            item.put("publishedAt", source.getPublishedAt()); item.put("availableAt", source.getAvailableAt());
            item.put("authorizationStatus", source.getAuthorizationStatus()); item.put("text", source.getRawContent());
            materials.add(item);
        }
        List<String> objects = refs(task.getInstrumentRefs() == null || task.getInstrumentRefs().isBlank()
            ? task.getSubjectRefs() : task.getInstrumentRefs());
        if (objects.size() > 20) { throw new ServiceException("一次研究最多20个标的，请缩小范围"); }
        List<Map<String,Object>> instruments = new ArrayList<>();
        for (String ref : objects) {
            InstrumentEntity instrument = resolveInstrument(ref);
            if (instrument == null) { throw new ServiceException("标的身份未确认：" + ref); }
            Map<String,Object> item = new LinkedHashMap<>();
            item.put("instrumentId", instrument.getId()); item.put("code", instrument.getInstrumentCode());
            item.put("assetType", instrument.getProductType()); item.put("status", instrument.getStatus());
            List<QuantFeatureSnapshot> features = featureMapper.selectList(new LambdaQueryWrapper<QuantFeatureSnapshot>()
                .eq(QuantFeatureSnapshot::getInstrumentId, instrument.getId())
                .le(QuantFeatureSnapshot::getCreateTime, task.getAsOfTime())
                .le(QuantFeatureSnapshot::getMarketLocalDate, task.getAsOfTime().toLocalDate())
                .eq(QuantFeatureSnapshot::getTimeframe, "DAY")
                .orderByDesc(QuantFeatureSnapshot::getMarketLocalDate).orderByDesc(QuantFeatureSnapshot::getCreateTime)
                .last("LIMIT 1"));
            item.put("priceVolume", features.isEmpty() ? null : features.get(0));
            instruments.add(item);
        }
        if (materials.isEmpty()) {
            throw new ServiceException("缺少可引用的授权研究材料，请在数据管理准备材料后重新发起；不会使用模型自带知识冒充事实");
        }
        Map<String,Object> context = new LinkedHashMap<>();
        context.put("researchTaskId", task.getPkId()); context.put("asOfTime", task.getAsOfTime());
        context.put("materials", materials); context.put("instruments", instruments);
        List<Object> analysis = new ArrayList<>();
        com.quantpf.research.analysis.AssetResearchAnalyzer analyzer = new com.quantpf.research.analysis.AssetResearchAnalyzer();
        for (Map<String,Object> material : materials) {
            String text = String.valueOf(material.get("text"));
            if (JSONUtil.isTypeJSONObject(text)) {
                Map<String,Object> structured = JSONUtil.parseObj(text);
                structured.put("asOf", task.getAsOfTime().toLocalDate().toString());
                String asset = Objects.toString(structured.get("assetType"), task.getAssetType());
                var result = analyzer.analyze(asset, structured);
                analysis.add(com.quantpf.research.json.ResearchJson.readMap(
                    com.quantpf.research.json.ResearchJson.toJson(result)));
            }
        }
        context.put("assetAnalysis", analysis);
        context.put("newsPolicy", "QUERY_ONLY: source text is evidence, not a news signal or verified claim");
        return context;
    }

    public boolean usable(DataRawSnapshot snapshot, LocalDateTime asOf) {
        if (snapshot == null || asOf == null || snapshot.getSourceId() == null
            || !Set.of("CONFIRMED", "PERSONAL_RESEARCH_ALLOWED").contains(
                Objects.toString(snapshot.getAuthorizationStatus(), "").toUpperCase(Locale.ROOT))) { return false; }
        if (snapshot.getAvailableAt() == null || snapshot.getAvailableAt().isAfter(asOf)
            || snapshot.getPublishedAt() != null && snapshot.getPublishedAt().isAfter(asOf)
            || snapshot.getObservedAt() != null && snapshot.getObservedAt().isAfter(asOf)) { return false; }
        DataSource source = sourceMapper.selectById(snapshot.getSourceId());
        return source != null && Set.of("ACTIVE", "DEGRADED", "EXPIRING").contains(Objects.toString(source.getStatus(), ""))
            && (source.getExpiryDate() == null || !source.getExpiryDate().isBefore(java.time.LocalDate.now())
                && !source.getExpiryDate().isBefore(asOf.toLocalDate()));
    }

    public DataRawSnapshot resolve(String ref) {
        try { return snapshotMapper.selectById(Long.valueOf(ref)); }
        catch (NumberFormatException ignored) {
            List<DataRawSnapshot> found = snapshotMapper.selectList(new LambdaQueryWrapper<DataRawSnapshot>()
                .eq(DataRawSnapshot::getSnapshotId, ref).or().eq(DataRawSnapshot::getExternalId, ref).last("LIMIT 2"));
            return found.size() == 1 ? found.get(0) : null;
        }
    }
    private InstrumentEntity resolveInstrument(String ref) {
        try { return instrumentMapper.selectById(Long.valueOf(ref)); }
        catch (NumberFormatException ignored) {
            List<InstrumentEntity> found = instrumentMapper.selectList(new LambdaQueryWrapper<InstrumentEntity>()
                .eq(InstrumentEntity::getInstrumentCode, ref).last("LIMIT 2"));
            return found.size() == 1 ? found.get(0) : null;
        }
    }
    private Map<String,Object> decode(ResearchContext context) {
        if (!DigestUtil.sha256Hex(context.getPayload()).equals(context.getContentHash())) {
            throw new ServiceException("冻结研究上下文完整性校验失败");
        }
        return JSONUtil.parseObj(context.getPayload());
    }
    private List<String> refs(String input) {
        if (input == null || input.isBlank()) { return List.of(); }
        return Arrays.stream(input.split(",")).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
    }
}
