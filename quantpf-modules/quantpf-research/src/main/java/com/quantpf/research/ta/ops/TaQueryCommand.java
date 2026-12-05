package com.quantpf.research.ta.ops;

/**
 * TA-2 查询入参（详设 §5.4 入参）。
 *
 * @param pcode         PCode（19 位）
 * @param tasCode       TASCode（1–24）
 * @param includeReport 是否要求 TA 返回报告描述
 */
public record TaQueryCommand(String pcode, String tasCode, boolean includeReport) {
}