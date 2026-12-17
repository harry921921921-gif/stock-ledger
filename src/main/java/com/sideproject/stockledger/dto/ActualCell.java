package com.sideproject.stockledger.dto;

import java.math.BigDecimal;

/**
 * 一個記帳數字的「實際／系統算」狀態（DR-092）：全部異動頁、股票頁交易紀錄共用。數字與標籤都由 Service 算好，模板只顯示。
 *
 * @param systemAmount 系統算的金額；算不出來（沒有除息資料、手記的還本）為 null
 * @param difference   記的金額 − 系統算的；沒有系統算的、或一樣時為 null
 * @param confirmed    已經照存摺、對帳單等對過（改成一樣的也算）
 * @param statusLabel  「系統算」「實際 · 照存摺」「還沒對過」
 */
public record ActualCell(BigDecimal systemAmount, BigDecimal difference, boolean confirmed, String statusLabel) {

	/** 可以改回系統算的：對過、而且有系統算的數字。 */
	public boolean revertible() {
		return confirmed && systemAmount != null;
	}

	/** 表格太擠時的短標籤（「實際 · 照存摺」→「實際」），完整的放在滑鼠停留提示。 */
	public String shortLabel() {
		int dot = statusLabel.indexOf(" · ");
		return dot < 0 ? statusLabel : statusLabel.substring(0, dot);
	}

}
