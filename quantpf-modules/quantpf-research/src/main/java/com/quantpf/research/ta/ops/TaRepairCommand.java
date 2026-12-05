package com.quantpf.research.ta.ops;

/**
 * TA-4 修复入参（详设 §5.6，字段名大小写严格）。
 *
 * @param pcode   19 位 PCode
 * @param tasCode TASCode
 * @param symbol  标的
 * @param action  recallback / reupload / reanalyze
 */
public record TaRepairCommand(String pcode, String tasCode, String symbol, String action) {
}