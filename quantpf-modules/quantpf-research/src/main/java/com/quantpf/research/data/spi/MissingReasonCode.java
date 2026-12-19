package com.quantpf.research.data.spi;

/**
 * 5.1 {@code missing[].reason_code} 枚举（兼容扩展，不改旧字段）。
 *
 * <p>口径见《QuantPF 后续任务详细设计与施工顺序》§1.3：</p>
 * <ul>
 *   <li>{@link #NOT_READY}：数据集尚未实现/尚未落库、占位；</li>
 *   <li>{@link #NO_PERMISSION}：无许可、无凭证、来源未授权；</li>
 *   <li>{@link #STALE}：数据存在但过期，{@code as_of} 填实际截止时点；</li>
 *   <li>{@link #EMPTY}：该标的/该字段确实无数据；</li>
 *   <li>{@link #UPSTREAM_ERROR}：上游、解析或数据库故障。</li>
 * </ul>
 */
public enum MissingReasonCode {
    NOT_READY,
    NO_PERMISSION,
    STALE,
    EMPTY,
    UPSTREAM_ERROR
}
