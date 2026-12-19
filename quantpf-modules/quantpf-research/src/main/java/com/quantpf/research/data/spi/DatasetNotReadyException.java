package com.quantpf.research.data.spi;

/** 数据集不可用（load 时抛出）。 */
public class DatasetNotReadyException extends RuntimeException {

    private final String dataset;
    private final MissingReasonCode reasonCode;

    public DatasetNotReadyException(String dataset, String message) {
        this(dataset, message, MissingReasonCode.NOT_READY);
    }

    public DatasetNotReadyException(String dataset, String message, MissingReasonCode reasonCode) {
        super(message);
        this.dataset = dataset;
        this.reasonCode = reasonCode == null ? MissingReasonCode.NOT_READY : reasonCode;
    }

    public String dataset() {
        return dataset;
    }

    public MissingReasonCode reasonCode() {
        return reasonCode;
    }
}
