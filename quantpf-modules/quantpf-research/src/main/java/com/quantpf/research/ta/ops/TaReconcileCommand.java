package com.quantpf.research.ta.ops;

import java.util.List;

/**
 * TA-3 对账入参（详设 §5.5）。
 *
 * @param dateFrom 起始日（含）
 * @param dateTo   结束日（含）
 * @param pCodes   限定 PCode（可空）
 * @param cursor   翻页游标
 * @param limit    每页条数 1–500
 */
public record TaReconcileCommand(String dateFrom, String dateTo, List<String> pCodes, String cursor, int limit) {
}