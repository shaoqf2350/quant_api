package com.quantpf.research.validation;

import lombok.Getter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 草稿校验结果（《详设_2 代码落地指导文档》§2.1.2：失败短路并写 error_code）。
 *
 * <p>{@code passed=false} 时 {@code errorCode} 取校验器编码
 * （SCHEMA_INVALID/SOURCE_UNRESOLVED/TIME_VISIBILITY_INVALID/AUTHORIZATION_BLOCKED/
 * SUBJECT_UNRESOLVED/CONFLICTED），与 {@code AiDraftValidationStatus} 枚举一一对应。</p>
 *
 * @author QuantPF
 */
@Getter
public class DraftValidationResult {

    /** 是否全部通过 */
    private final boolean passed;

    /** 首个失败的错误码（通过时为 null） */
    private final String errorCode;

    /** 普通语言说明（阻断原因，界面可直接展示） */
    private final String detail;

    /** 逐项校验结果（六项；短路后未执行的项标记 SKIPPED），用于写回 draft.validation_result */
    private final List<Item> items = new ArrayList<>();

    private DraftValidationResult(boolean passed, String errorCode, String detail) {
        this.passed = passed;
        this.errorCode = errorCode;
        this.detail = detail;
    }

    /**
     * 校验通过。
     */
    public static DraftValidationResult ok(String detail) {
        return new DraftValidationResult(true, null, detail);
    }

    /**
     * 校验失败（携带首个失败项的错误码与普通语言原因）。
     */
    public static DraftValidationResult fail(String errorCode, String detail) {
        return new DraftValidationResult(false, errorCode, detail);
    }

    /**
     * 追加逐项结果（包内编排使用）。
     */
    public void addItem(Item item) {
        if (item != null) {
            items.add(item);
        }
    }

    /**
     * 逐项结果只读视图。
     */
    public List<Item> itemViews() {
        return Collections.unmodifiableList(items);
    }

    /**
     * 单项校验结果。
     *
     * @param validator 校验器编码（DraftValidator.code()）
     * @param order     执行顺序
     * @param state     PASSED/FAILED/SKIPPED（短路后未执行）
     * @param detail    普通语言说明
     */
    public record Item(String validator, int order, String state, String detail) {

        public static Item passed(String validator, int order, String detail) {
            return new Item(validator, order, "PASSED", detail);
        }

        public static Item failed(String validator, int order, String detail) {
            return new Item(validator, order, "FAILED", detail);
        }

        public static Item skipped(String validator, int order) {
            return new Item(validator, order, "SKIPPED", "前序校验失败，短路未执行");
        }
    }
}
