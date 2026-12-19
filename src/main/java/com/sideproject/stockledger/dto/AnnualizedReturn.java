package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

import com.sideproject.stockledger.calculator.XirrCalculator;

/**
 * 年化報酬率 XIRR（DR-100），由 TradeService 算好給頁面。
 *
 * @param status       OK：percent 有值；UNDER_ONE_YEAR：顯示「未滿一年」；UNAVAILABLE：顯示「—」
 * @param percent      年化報酬率（%），小數 2 位；status 不是 OK 時為 null
 * @param openingSince 有期初持股時最早的期初日（提示「期初持股從這天起算」）；沒有為 null
 */
public record AnnualizedReturn(XirrCalculator.Status status, BigDecimal percent, LocalDate openingSince) {

	public static final AnnualizedReturn UNAVAILABLE = new AnnualizedReturn(XirrCalculator.Status.UNAVAILABLE, null, null);

	public boolean ok() {
		return status == XirrCalculator.Status.OK;
	}

	public boolean underOneYear() {
		return status == XirrCalculator.Status.UNDER_ONE_YEAR;
	}

}
