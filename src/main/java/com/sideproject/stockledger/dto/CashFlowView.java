package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;

import com.sideproject.stockledger.calculator.CashFlowCalculator;

/**
 * 現金流頁（現金流設計文件 5、7）：本月起 12 個月每月的配息、固定收入、借款、固定支出與結餘，以及展開明細。
 *
 * @param months          每個月一列，舊的在前；每列的 lines 是展開明細（照日期）
 * @param total           12 個月合計
 * @param dividendTotal   一年配息合計
 * @param interestTotal   一年借款利息合計（正數）
 * @param coveragePercent 配息是利息的幾 %（整數）；利息 0 時為 null
 * @param tightest        結餘最少的月份
 * @param currentMonth    本月（畫面標「今天以後」）
 */
public record CashFlowView(List<CashFlowCalculator.Month> months, CashFlowCalculator.Month total,
		BigDecimal dividendTotal, BigDecimal interestTotal, BigDecimal coveragePercent,
		CashFlowCalculator.Month tightest, YearMonth currentMonth) {
}
