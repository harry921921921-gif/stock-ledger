package com.sideproject.stockledger.dto;

import java.time.LocalDate;

import com.sideproject.stockledger.calculator.HistoricalReturn;

/**
 * 報酬計算機「從股票帶入」那一塊（spec 5.7，DR-102）。數字都由 Service 算好。
 *
 * @param periodText 期間長度，例如「23 年 5 個月」
 * @param note 起點說明（資料起點晚於上市日時），沒有就是 null
 * @param tpex 上櫃：畫面加註上櫃的面額變更與 ETF 反分割沒有納入
 * @param problem 算不出來的原因；不是 null 時其他數字都不顯示
 */
public record StockReturnView(String code, String name, String kindLabel, String marketLabel, LocalDate start,
		LocalDate end, String periodText, HistoricalReturn result, String note, boolean tpex, String problem) {

	public static StockReturnView problem(String code, String name, String problem) {
		return new StockReturnView(code, name, null, null, null, null, null, null, null, false, problem);
	}

}
