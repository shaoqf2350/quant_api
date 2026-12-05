package com.quantpf.research.seminar;

import org.dromara.common.core.exception.ServiceException;

/** Stable R.code values; callers must not branch on error message text. */
public final class SeminarErrors {
    public static final int INVALID_INPUT = 46200;
    public static final int INVALID_ENUM = 46201;
    public static final int VERSION_CONFLICT = 46202;
    public static final int INVALID_STATE = 46203;
    public static final int UNSUPPORTED = 46204;
    public static final int CODE_CAPACITY = 46205;
    public static final int NOT_FOUND = 46206;
    /** 报告已被人工审核拒绝：不可下载（业务语义 403，R.code 承载）。 */
    public static final int REVIEW_REJECTED = 46207;
    /** 报告仍待人工审核且任务处于待审核：稍后再试（业务语义 409）。 */
    public static final int PENDING_REVIEW = 46208;
    /** 产物状态不就绪：state!=AVAILABLE 或 validation_state!=PASSED。 */
    public static final int ARTIFACT_NOT_READY = 46209;

    private SeminarErrors() {}

    static ServiceException reviewRejected() {
        return new ServiceException("报告已被审核拒绝，不可下载", REVIEW_REJECTED);
    }

    static ServiceException pendingReview() {
        return new ServiceException("报告仍在人工审核，审核结束后可下载", PENDING_REVIEW);
    }

    static ServiceException artifactNotReady() {
        return new ServiceException("产物未就绪，暂不可下载", ARTIFACT_NOT_READY);
    }

    static ServiceException invalid(String field) {
        return new ServiceException("研讨参数无效：" + field, INVALID_INPUT);
    }

    static ServiceException unknownEnum(String field) {
        return new ServiceException("研讨枚举值无效：" + field, INVALID_ENUM);
    }

    static ServiceException conflict() {
        return new ServiceException("研讨任务版本已变化，请刷新后重试", VERSION_CONFLICT);
    }

    static ServiceException state() {
        return new ServiceException("当前研讨状态不允许该操作", INVALID_STATE);
    }

    static ServiceException unsupported(String operation) {
        return new ServiceException("当前环境未开通：" + operation, UNSUPPORTED);
    }

    static ServiceException notFound() {
        return new ServiceException("研讨资源不存在或不在当前访问范围内", NOT_FOUND);
    }
}
