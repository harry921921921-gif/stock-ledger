package com.sideproject.stockledger.dto;

import java.time.LocalDate;
import java.util.List;

/**
 * 持股股數對帳的結果（DR-092 第 4 階段）：帳上和券商不一樣時列出可能漏記的配股、分割，帶去補那一筆。數字由 Service 算好。
 *
 * @param difference 券商 − 帳上（正數＝帳上少記）
 * @param causes     可能漏記的配股、分割；股數一樣或找不到公告時為空
 */
public record ShareCheck(Long stockId, String code, long ledgerShares, long brokerShares, long difference,
		List<Cause> causes) {

	public boolean matches() {
		return difference == 0;
	}

	/** 差幾股（正數），畫面寫「帳上少記／多記 N 股」。 */
	public long gap() {
		return Math.abs(difference);
	}

	/**
	 * 可能漏記的一筆。
	 *
	 * @param split     true＝分割或面額變更（帶去「記分割」），false＝配股（帶去「記一筆配股」）
	 * @param ratioText 公告上的比例，照原樣顯示
	 */
	public record Cause(boolean split, LocalDate date, String ratioText) {
	}

}
