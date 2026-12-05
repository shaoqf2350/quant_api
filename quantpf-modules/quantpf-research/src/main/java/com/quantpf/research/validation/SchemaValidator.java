package com.quantpf.research.validation;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.quantpf.domain.enums.ResearchTaskType;
import com.quantpf.domain.enums.AgentStance;
import com.quantpf.domain.enums.ResearchDirection;
import com.quantpf.domain.enums.ResearchPeriod;
import com.quantpf.research.support.JsonSafe;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * ① Schema 校验器（《详设_2 代码落地指导文档》§1.6 六重校验之首 / §2.7-9）。
 *
 * <p>规则（v1 务实版）：</p>
 * <ul>
 *     <li>outputs 必须非空，且含 summary 或任一结构化主体（factCandidates/impactVariables/
 *         transmissionChain/predictionDraft/resultSummary/consensus/title）；</li>
 *     <li>出现的枚举字段值必须合法（direction→ResearchDirection、researchPeriod→ResearchPeriod、
 *         messages[].stance→AgentStance）。</li>
 * </ul>
 *
 * <p>失败：保存原响应标 SCHEMA_INVALID，不盲重试，不生成 claim。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
public class SchemaValidator implements DraftValidator {

    /** 结构化主体键：任一非空即视为有主体输出 */
    private static final String[] BODY_KEYS = {
        "factCandidates", "impactVariables", "transmissionChain", "predictionDraft",
        "resultSummary", "consensus", "title", "messages"
    };

    @Override
    public int getOrder() {
        return 10;
    }

    @Override
    public String code() {
        return "SCHEMA_INVALID";
    }

    @Override
    public DraftValidationResult validate(DraftValidationContext ctx) {
        Map<String, Object> outputs = ctx.getOutputs();
        if (outputs == null || outputs.isEmpty()) {
            return DraftValidationResult.fail(code(), "Dify 输出为空，无法进入研究链（Schema 校验失败）");
        }
        boolean hasSummary = outputs.get("summary") instanceof String summary && StrUtil.isNotBlank(summary);
        boolean hasBody = false;
        for (String key : BODY_KEYS) {
            if (hasContent(outputs.get(key))) {
                hasBody = true;
                break;
            }
        }
        if (!hasSummary && !hasBody) {
            return DraftValidationResult.fail(code(),
                "输出缺少 summary 或结构化主体（factCandidates/impactVariables/transmissionChain 等），Schema 校验失败");
        }
        // 只有事实抽取任务强制事实候选；问答、影响分析、辩论等不强制伪造事实输出。
        if (ResearchTaskType.EVENT_FACT_EXTRACTION.name().equals(ctx.getTask().getTaskType())) {
            var facts = JsonSafe.listOfMaps(outputs.get("factCandidates"));
            if (facts.isEmpty() || facts.stream().anyMatch(fact ->
                !(fact.get("statement") instanceof String statement) || StrUtil.isBlank(statement))) {
                return DraftValidationResult.fail(code(), "事实抽取任务必须提供非空 factCandidates[].statement");
            }
        }
        // 枚举字段合法性（存在才校验，宽松处理缺省）
        String invalid = checkEnums(outputs);
        if (invalid != null) {
            return DraftValidationResult.fail(code(), invalid);
        }
        return DraftValidationResult.ok("Schema 校验通过");
    }

    /**
     * 枚举字段校验；返回 null 表示全部合法，否则返回普通语言失败原因。
     */
    private String checkEnums(Map<String, Object> outputs) {
        String direction = firstNonBlank(JsonSafe.str(outputs, "directionCandidate"), JsonSafe.str(outputs, "direction"));
        if (direction != null && !isEnumName(ResearchDirection.class, direction)) {
            return StrUtil.format("方向字段值 [{}] 非法（须为 ResearchDirection 枚举）", direction);
        }
        String period = JsonSafe.str(outputs, "researchPeriod");
        if (period != null && !isEnumName(ResearchPeriod.class, period)) {
            return StrUtil.format("研究周期字段值 [{}] 非法（须为 SHORT/MEDIUM/LONG）", period);
        }
        for (Map<String, Object> message : JsonSafe.listOfMaps(outputs.get("messages"))) {
            String stance = JsonSafe.str(message, "stance");
            if (stance != null && !isEnumName(AgentStance.class, stance)) {
                return StrUtil.format("角色立场字段值 [{}] 非法（须为 BULLISH/BEARISH/NEUTRAL）", stance);
            }
        }
        return null;
    }

    private boolean hasContent(Object value) {
        if (value instanceof String text) {
            if (StrUtil.isBlank(text) || "null".equalsIgnoreCase(text.trim())) {
                return false;
            }
            try {
                if (JSONUtil.isTypeJSONArray(text)) {
                    return hasContent(JSONUtil.parseArray(text));
                }
                if (JSONUtil.isTypeJSONObject(text)) {
                    return hasContent(JSONUtil.parseObj(text));
                }
            } catch (RuntimeException invalidJson) {
                return false;
            }
            return true;
        }
        if (value instanceof Map<?, ?> map) {
            return map.values().stream().anyMatch(this::hasContent);
        }
        if (value instanceof Iterable<?> list) {
            for (Object item : list) {
                if (hasContent(item)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isEnumName(Class<? extends Enum<?>> enumClass, String value) {
        for (Enum<?> item : enumClass.getEnumConstants()) {
            if (item.name().equalsIgnoreCase(value)) {
                return true;
            }
        }
        return false;
    }

    private String firstNonBlank(String a, String b) {
        return StrUtil.isNotBlank(a) ? a : (StrUtil.isNotBlank(b) ? b : null);
    }
}
