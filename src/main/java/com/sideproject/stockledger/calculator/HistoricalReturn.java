package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 一段期間的含息總報酬（spec 5.7）。
 *
 * @param days 起點到終點的天數
 * @param multiple 含息總倍數，HALF_UP 到小數 4 位
 * @param annualizedPercent 含息年化報酬率（%），HALF_UP 到小數 2 位；不滿 365 天不年化，為 null
 * @param periodPercent 期間總報酬率（%）＝ (倍數 − 1) × 100，HALF_UP 到小數 2 位
 */
public record HistoricalReturn(LocalDate start, LocalDate end, long days, BigDecimal multiple,
		BigDecimal annualizedPercent, BigDecimal periodPercent) {
}
