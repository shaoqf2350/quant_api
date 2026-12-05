package com.quantpf.research.validation;

import cn.hutool.core.util.StrUtil;
import com.quantpf.domain.entity.DataRawSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * ③ 时间可见性校验器（《详设_2 代码落地指导文档》§2.7-11，点时正确性红线）。
 *
 * <p>引用材料的 publishedAt / availableAt 必须 ≤ 任务 as_of_time；晚于研究时点的数据
 * 属于"未来信息"，标 TIME_VISIBILITY_INVALID 阻断当前时点使用。
 * 任务缺少研究时点、材料缺少系统可获得时间时不可确认点时可见性，保守阻断。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
public class TimeVisibilityValidator implements DraftValidator {

    @Override
    public int getOrder() {
        return 30;
    }

    @Override
    public String code() {
        return "TIME_VISIBILITY_INVALID";
    }

    @Override
    public DraftValidationResult validate(DraftValidationContext ctx) {
        LocalDateTime asOf = ctx.getTask().getAsOfTime();
        if (asOf == null) {
            return DraftValidationResult.fail(code(), "任务缺少研究时点，无法确认材料点时可见性；待人工核验");
        }
        Object cached = ctx.getAttribute(CitationValidator.ATTR_MATERIALS);
        if (!(cached instanceof Map<?, ?> materials) || materials.isEmpty()) {
            return DraftValidationResult.fail(code(), "无已解析材料，无法确认时间可见性；待人工核验");
        }
        List<String> violations = new ArrayList<>();
        for (Map.Entry<?, ?> entry : materials.entrySet()) {
            if (!(entry.getValue() instanceof DataRawSnapshot snapshot)) {
                violations.add("材料[" + entry.getKey() + "]解析结果无效，无法确认时间可见性");
                continue;
            }
            String ref = String.valueOf(entry.getKey());
            LocalDateTime publishedAt = snapshot.getPublishedAt();
            LocalDateTime availableAt = snapshot.getAvailableAt();
            if (availableAt == null) {
                violations.add(StrUtil.format("材料[{}]缺少系统可获得时间，不能以发布时间代替可见时间", ref));
            } else if (snapshot.getObservedAt() != null && snapshot.getObservedAt().isAfter(asOf)) {
                violations.add(StrUtil.format("材料[{}]系统观察时间晚于研究时点", ref));
            }
            if (publishedAt != null && publishedAt.isAfter(asOf)) {
                violations.add(StrUtil.format("材料[{}]发布时间 {} 晚于研究时点 {}", ref, publishedAt, asOf));
            } else if (availableAt != null && availableAt.isAfter(asOf)) {
                violations.add(StrUtil.format("材料[{}]可见时间 {} 晚于研究时点 {}", ref, availableAt, asOf));
            }
        }
        if (!violations.isEmpty()) {
            return DraftValidationResult.fail(code(), StrUtil.format(
                "引用数据在研究时点尚不可见（防未来函数），共 {} 条：{}",
                violations.size(), StrUtil.join("；", violations.subList(0, Math.min(violations.size(), 5)))));
        }
        return DraftValidationResult.ok("引用材料时间可见性校验通过");
    }
}
