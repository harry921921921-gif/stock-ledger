package com.sideproject.stockledger.dto;

import java.math.BigDecimal;

/**
 * 借款剩餘本金對帳的結果（DR-092 第 3 階段，使用者 2026-12-17 選「只引導補記」）：和銀行 App 的剩餘本金比，
 * 不一樣時帶去補漏記或改錯的那一筆，不記任何調整。數字由 LoanService 算好。
 *
 * @param difference   銀行 − 帳上（負數＝銀行比較少，可能漏記還本；正數＝銀行比較多，可能還本記多了或漏記再動撥）
 * @param repayable    可以從「還本／提前還本」補（沒還清、不是走「還款／到期處理」的）
 * @param settle       還沒還清的股票質押：還本要從「還款／到期處理」記
 * @param redrawable   可以「再動撥」（股票質押、不是每月固定還款）
 * @param monthlyFixed 每月固定還款：每期本金可能和銀行分法不同，帶去「看紀錄」逐期改
 */
public record PrincipalCheck(Long loanId, BigDecimal ledger, BigDecimal bank, BigDecimal difference,
		boolean repayable, boolean settle, boolean redrawable, boolean monthlyFixed) {

	public boolean matches() {
		return difference.signum() == 0;
	}

	/** 銀行比較少（帳上多記了本金）。 */
	public boolean lowerAtBank() {
		return difference.signum() < 0;
	}

	/** 差多少（正數）。 */
	public BigDecimal gap() {
		return difference.abs();
	}

}
