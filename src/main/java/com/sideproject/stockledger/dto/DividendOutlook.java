package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 持股表「預估年配息」展開列（DR-093）。數字都由 TradeService 算好，模板只顯示。
 *
 * @param systemTimes   系統數的過去 12 個月除息次數；沒有為 null
 * @param manualSetting 管理者手動設定的次數（共用資料）；沒設定為 null
 * @param shortHistory  資料不滿一年，系統數的次數可能偏少
 * @param next          下次配息（已公告、還沒發放）；沒有為 null
 * @param recent        最近幾次除息（新的在前）
 */
public record DividendOutlook(Integer systemTimes, Integer manualSetting, boolean shortHistory, NextDividend next,
		List<RecentDividend> recent) {

	/**
	 * @param estimate 約略入帳：每股 × 股數（還沒除息用今天的持股）− 二代健保
	 */
	public record NextDividend(LocalDate payDate, LocalDate exDate, BigDecimal perShare, BigDecimal estimate) {
	}

	public record RecentDividend(LocalDate exDate, BigDecimal perShare) {
	}

	/** 手動設定的優先。 */
	public boolean manualTimes() {
		return manualSetting != null;
	}

	/** 次數下面那行說明。 */
	public String timesSource() {
		if (manualTimes()) {
			return systemTimes == null ? "手動設定" : "手動設定（系統數 " + systemTimes + " 次）";
		}
		if (systemTimes == null) {
			return "過去 12 個月沒有除息資料";
		}
		return "系統數：過去 12 個月除息 " + systemTimes + " 次" + (shortHistory ? "（資料不滿一年）" : "");
	}

}
