package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 總資產走勢圖（DR-091）：過去每個月的月底加上今天。數字與折線座標都由 TotalAssetsService 算好，模板只顯示。
 *
 * @param points     舊的在前；沒有任何資料時是空的
 * @param assetsLine 總資產折線（SVG polyline 的 points，viewBox 0 0 600 200）
 * @param netLine    淨資產折線
 * @param top        圖的最上面代表的金額（所有點裡最大的）
 * @param bottom     圖的最下面代表的金額（所有點裡最小的，可能是負數）
 */
public record NetWorthTrend(List<TrendPoint> points, String assetsLine, String netLine, BigDecimal top,
		BigDecimal bottom) {

	/** 只有一個點時看不出走勢，畫面只顯示表格。 */
	public boolean drawable() {
		return points.size() >= 2;
	}

	/**
	 * @param totalAssets 股票市值（那天以前最新的收盤價）＋現金
	 * @param debt        借款剩餘本金
	 * @param netWorth    總資產 − 借款
	 * @param x           在圖上的 x
	 * @param assetsY     總資產在圖上的 y
	 * @param netY        淨資產在圖上的 y
	 */
	public record TrendPoint(LocalDate date, BigDecimal totalAssets, BigDecimal debt, BigDecimal netWorth, BigDecimal x,
			BigDecimal assetsY, BigDecimal netY) {
	}

}
