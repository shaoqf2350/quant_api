package com.quantpf.research.validation;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ⑤ 身份校验器（《详设_2 代码落地指导文档》§1.6：六重校验之"身份"）。
 *
 * <p>task.instrumentRefs 与 outputs.subjectCandidates 提供的标的 ID/代码必须能在模块一
 * 标的台账（{@code InstrumentMapper}）解析；解析不到 → SUBJECT_UNRESOLVED，阻断升级。
 * 未提供任何主体引用时放行（v1 务实：新闻类任务可无标的）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubjectValidator implements DraftValidator {

    /** subjectCandidates 条目中可能承载标的身份的键 */
    private static final String[] SUBJECT_KEYS = {"instrumentId", "instrumentRef", "id", "ref", "instrumentCode"};

    private final InstrumentMapper instrumentMapper;

    @Override
    public int getOrder() {
        return 50;
    }

    @Override
    public String code() {
        return "SUBJECT_UNRESOLVED";
    }

    @Override
    public DraftValidationResult validate(DraftValidationContext ctx) {
        Set<String> refs = new LinkedHashSet<>();
        // 1) 任务冻结的标的引用（CSV）
        String instrumentRefs = ctx.getTask().getInstrumentRefs();
        if (StrUtil.isNotBlank(instrumentRefs)) {
            for (String ref : instrumentRefs.split(",")) {
                if (StrUtil.isNotBlank(ref)) {
                    refs.add(ref.trim());
                }
            }
        }
        // 2) Dify 输出的主体候选（不可信输入，逐层判空）
        for (Map<String, Object> candidate : JsonSafe.listOfMaps(ctx.getOutputs().get("subjectCandidates"))) {
            for (String key : SUBJECT_KEYS) {
                String value = JsonSafe.str(candidate, key);
                if (StrUtil.isNotBlank(value)) {
                    refs.add(value.trim());
                }
            }
        }
        if (refs.isEmpty()) {
            return DraftValidationResult.ok("未提供主体引用，跳过身份校验");
        }

        List<Long> numericIds = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        for (String ref : refs) {
            Long asId = JsonSafe.toLong(ref);
            if (asId != null) {
                numericIds.add(asId);
            } else {
                codes.add(ref);
            }
        }
        Set<String> resolved = new LinkedHashSet<>();
        if (!numericIds.isEmpty()) {
            for (List<Long> batch : MaterialRefResolver.partition(numericIds, MaterialRefResolver.BATCH_SIZE)) {
                List<InstrumentEntity> found = instrumentMapper.selectBatchIds(batch);
                if (found != null) {
                    for (InstrumentEntity entity : found) {
                        if (entity != null && entity.getId() != null) {
                            resolved.add(String.valueOf(entity.getId()));
                        }
                    }
                }
            }
        }
        if (!codes.isEmpty()) {
            for (List<String> batch : MaterialRefResolver.partition(codes, MaterialRefResolver.BATCH_SIZE)) {
                List<InstrumentEntity> found = instrumentMapper.selectList(
                    new LambdaQueryWrapper<InstrumentEntity>().in(InstrumentEntity::getInstrumentCode, batch));
                if (found != null) {
                    for (InstrumentEntity entity : found) {
                        if (entity != null && entity.getInstrumentCode() != null) {
                            resolved.add(entity.getInstrumentCode());
                        }
                    }
                }
            }
        }
        List<String> unresolved = refs.stream().filter(ref -> !resolved.contains(ref)).toList();
        if (!unresolved.isEmpty()) {
            return DraftValidationResult.fail(code(), StrUtil.format(
                "以下标的/主体身份在模块一标的台账中无法解析（{}）：{}", code(), StrUtil.join("、", unresolved)));
        }
        return DraftValidationResult.ok(StrUtil.format("全部 {} 个主体引用解析成功", refs.size()));
    }
}
