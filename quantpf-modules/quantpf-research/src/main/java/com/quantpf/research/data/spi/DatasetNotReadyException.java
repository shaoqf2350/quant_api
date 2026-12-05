package com.quantpf.research.data.spi;

/** 数据集不可用（load 时抛出）。 */
public class DatasetNotReadyException extends RuntimeException {
    private final String dataset;

    public DatasetNotReadyException(String dataset, String message) {
        super(message);
        this.dataset = dataset;
    }

    public String dataset() {
        return dataset;
    }
}