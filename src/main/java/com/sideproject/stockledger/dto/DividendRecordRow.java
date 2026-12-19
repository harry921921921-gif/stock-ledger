package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 股票頁「最近的配息」一列（DR-092 第 1 階段）：記的金額和系統算的並列。數字與標籤都由 TradeService 算好，模板只顯示。
 *
 * @param amount       記的入帳金額
 * @param systemAmount 系統算的入帳金額（應領 − 二代健保，照入帳日以前最近一次除息）；找不到除息資料為 null
 * @param difference   amount − systemAmount；沒有系統算的為 null
 * @param confirmed    已經照存摺、對帳單等對過（改成一樣的也算）
 * @param statusLabel  「系統算」「實際 · 照存摺」「還沒對過」
 */
public record DividendRecordRow(Long id, LocalDate date, String stockLabel, BigDecimal amount, BigDecimal systemAmount,
		BigDecimal difference, boolean confirmed, String statusLabel) {

	/** 可以改回系統算的：對過、而且有系統算的數字。 */
	public boolean revertible() {
		return confirmed && systemAmount != null;
	}

}
