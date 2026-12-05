package com.quantpf.research.data.spi;

/** 入参非法（400 INVALID_PARAM）。 */
public class DatasetInvalidParamException extends RuntimeException {
    public DatasetInvalidParamException(String message) {
        super(message);
    }
}