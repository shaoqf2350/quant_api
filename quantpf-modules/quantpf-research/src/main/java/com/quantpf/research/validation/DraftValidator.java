package com.quantpf.research.validation;

/**
 * 草稿校验器接口（《详设_2 代码落地指导文档》§2.1.2 责任链：六校验器独立可插拔、可单测）。
 *
 * <p>执行顺序：Schema(10) → Citation(20) → TimeVisibility(30) → Authorization(40)
 * → Subject(50) → Conflict(60)；由 {@link DraftValidationChain} 按 {@link #getOrder()} 升序编排，
 * 任一失败短路。</p>
 *
 * @author QuantPF
 */
public interface DraftValidator {

    /**
     * 执行顺序（小者先）。
     */
    int getOrder();

    /**
     * 校验器编码（= 失败时写入 draft.validation_error_code 的枚举名，
     * 与 {@code AiDraftValidationStatus} 对齐）。
     */
    String code();

    /**
     * 执行校验。
     *
     * @param ctx 校验上下文（task/draft/outputs，outputs 为不可信外部输入，取值必须判空）
     * @return 校验结果（passed / errorCode / detail）
     */
    DraftValidationResult validate(DraftValidationContext ctx);
}
