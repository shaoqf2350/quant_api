package com.quantpf.research.validation;

import com.quantpf.domain.entity.AiResearchDraft;
import com.quantpf.domain.entity.ResearchTask;
import lombok.Getter;

import java.util.HashMap;
import java.util.Map;

/**
 * 草稿校验上下文（《详设_2 代码落地指导文档》§2.1.2 责任链）。
 *
 * <p>承载校验链单次执行所需的全部输入：任务（点时/授权基准）、AI 草稿实体、
 * 解析后的 Dify outputs（<strong>一律视为不可信外部输入</strong>）。</p>
 *
 * <p>{@link #attributes} 为链内共享的可变缓存（如引用校验器解析出的材料 Map），
 * 供后续校验器复用，避免重复查库（查询次数控制硬要求 §2.1.3）。</p>
 *
 * @author QuantPF
 */
@Getter
public class DraftValidationContext {

    /** 研究任务（非空） */
    private final ResearchTask task;

    /** AI 草稿实体（已落库，非空） */
    private final AiResearchDraft draft;

    /** 解析后的 Dify outputs（外部输入，可能为空 Map，取值必须判空） */
    private final Map<String, Object> outputs;

    /** 链内共享缓存（材料解析结果等，key 由各校验器约定） */
    private final Map<String, Object> attributes = new HashMap<>();

    public DraftValidationContext(ResearchTask task, AiResearchDraft draft, Map<String, Object> outputs) {
        this.task = task;
        this.draft = draft;
        this.outputs = outputs == null ? Map.of() : outputs;
    }

    /**
     * 写入链内共享属性。
     */
    public void putAttribute(String key, Object value) {
        attributes.put(key, value);
    }

    /**
     * 读取链内共享属性（不存在返回 null）。
     */
    public Object getAttribute(String key) {
        return attributes.get(key);
    }
}
