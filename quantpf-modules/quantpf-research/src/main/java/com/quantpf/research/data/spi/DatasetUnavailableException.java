package com.quantpf.research.data.spi;

/** 数据集提供方未实现（占位 ⇒ 503 UNAVAILABLE，不是 NOT_READY 视图）。 */
public class DatasetUnavailableException extends RuntimeException {
    private final String dataset;

    public DatasetUnavailableException(String dataset) {
        super("数据集提供方未实现：" + dataset);
        this.dataset = dataset;
    }

    public String dataset() {
        return dataset;
    }
}