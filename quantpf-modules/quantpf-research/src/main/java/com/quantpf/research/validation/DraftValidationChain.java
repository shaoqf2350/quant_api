package com.quantpf.research.validation;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 草稿六重校验责任链（《详设_2 代码落地指导文档》§2.1.2 / §2.7-9~12）。
 *
 * <p>Spring 注入全部 {@link DraftValidator} 实现，按 {@code getOrder()} 升序依次执行：
 * Schema → 引用 → 时间可见性 → 授权 → 身份 → 冲突。<strong>任一失败短路</strong>，
 * 未执行的校验器在逐项结果中标记 SKIPPED；失败不盲重试、保存原响应，
 * 校验失败的草稿不得升级 claim/card/brief（详设_2 §26.5）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
public class DraftValidationChain {

    /** 已排序的校验器链（构造期排序，运行期只读） */
    private final List<DraftValidator> validators;

    public DraftValidationChain(List<DraftValidator> validators) {
        List<DraftValidator> sorted = new ArrayList<>(validators == null ? List.of() : validators);
        sorted.sort(Comparator.comparingInt(DraftValidator::getOrder));
        this.validators = List.copyOf(sorted);
        log.info("草稿校验链装配完成：{}",
            this.validators.stream().map(v -> v.getOrder() + ":" + v.code()).toList());
    }

    /**
     * 执行六重校验（失败短路），返回总结果 + 逐项结果。
     *
     * @param ctx 校验上下文
     * @return 聚合结果（items 含六项逐项结果，短路项为 SKIPPED）
     */
    public DraftValidationResult validate(DraftValidationContext ctx) {
        DraftValidationResult failed = null;
        List<DraftValidationResult.Item> items = new ArrayList<>(validators.size());
        for (DraftValidator validator : validators) {
            if (failed != null) {
                // 短路：后续校验器不再执行，逐项结果标记 SKIPPED
                items.add(DraftValidationResult.Item.skipped(validator.code(), validator.getOrder()));
                continue;
            }
            DraftValidationResult single;
            try {
                single = validator.validate(ctx);
            } catch (Exception e) {
                // 校验器自身异常按失败处理（保守阻断，不放行不可信草稿）
                log.error("草稿校验器执行异常，按失败短路：validator={}，taskId={}，draftId={}",
                    validator.code(), ctx.getTask() == null ? null : ctx.getTask().getPkId(),
                    ctx.getDraft() == null ? null : ctx.getDraft().getPkId(), e);
                single = DraftValidationResult.fail(validator.code(), "校验器执行异常：" + e.getMessage());
            }
            if (single == null) {
                single = DraftValidationResult.fail(validator.code(), "校验器返回空结果，保守判失败");
            }
            if (single.isPassed()) {
                items.add(DraftValidationResult.Item.passed(validator.code(), validator.getOrder(), single.getDetail()));
            } else {
                items.add(DraftValidationResult.Item.failed(validator.code(), validator.getOrder(), single.getDetail()));
                failed = single;
                log.warn("草稿校验未通过（短路）：validator={}，errorCode={}，detail={}，taskId={}，draftId={}",
                    validator.code(), single.getErrorCode(), single.getDetail(),
                    ctx.getTask() == null ? null : ctx.getTask().getPkId(),
                    ctx.getDraft() == null ? null : ctx.getDraft().getPkId());
            }
        }
        DraftValidationResult result = failed != null
            ? DraftValidationResult.fail(failed.getErrorCode(), failed.getDetail())
            : DraftValidationResult.ok("六重校验全部通过");
        items.forEach(result::addItem);
        return result;
    }
}
