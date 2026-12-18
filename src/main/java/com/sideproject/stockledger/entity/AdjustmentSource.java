package com.sideproject.stockledger.entity;

import java.time.LocalDate;

/**
 * 歷史價格調整事件的官方來源（spec 5.7、7.1-8，DR-101）。
 * {@code firstDate} 是官方表最早查得到的日子（查證筆記 2026-12-18-return-estimate-data-research）；
 * {@code yearly} 為 true 的表很慢，一年一年抓，其他的小表一次抓全部。
 */
public enum AdjustmentSource {

	/** 證交所除權除息計算結果表（TWT49U）。 */
	TWSE_EX_RIGHT(LocalDate.of(2003, 5, 5), true),
	/** 證交所 ETF 分割（含反分割）恢復買賣參考價（TWTCAU）。 */
	TWSE_ETF_SPLIT(LocalDate.of(2003, 1, 1), false),
	/** 證交所變更面額恢復買賣參考價（TWTB8U）。 */
	TWSE_PAR(LocalDate.of(2003, 1, 1), false),
	/** 證交所減資恢復買賣參考價（TWTAUU）。 */
	TWSE_REDUCTION(LocalDate.of(2011, 1, 1), false),
	/** 櫃買中心除權除息計算結果表（exDailyQ）。 */
	TPEX_EX_RIGHT(LocalDate.of(2007, 1, 1), true),
	/** 櫃買中心 ETF 分割恢復買賣參考價（etfSplitRslt）。 */
	TPEX_ETF_SPLIT(LocalDate.of(2007, 1, 1), false),
	/** 櫃買中心減資恢復買賣參考價（revivt）。 */
	TPEX_REDUCTION(LocalDate.of(2013, 1, 1), false);

	private final LocalDate firstDate;

	private final boolean yearly;

	AdjustmentSource(LocalDate firstDate, boolean yearly) {
		this.firstDate = firstDate;
		this.yearly = yearly;
	}

	public LocalDate firstDate() {
		return firstDate;
	}

	public boolean yearly() {
		return yearly;
	}

}
