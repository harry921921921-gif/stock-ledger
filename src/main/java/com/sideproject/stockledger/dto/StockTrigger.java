package com.sideproject.stockledger.dto;

import java.math.BigDecimal;

/**
 * 整戶維持率「以股票看」的一列（C3，DR-090）：只有這一檔跌、其他不動時，跌多少、跌破哪個價格整戶會到提醒線或追繳線。
 * 同一檔押在好幾筆借款時合併成一列。數字都由 LoanService 用 AccountMaintenanceCalculator 算好，模板只顯示。
 *
 * @param price            最新收盤價（擔保市值 ÷ 股數）
 * @param warnDropPercent  只有它跌，跌多少 % 到提醒線；≥ 100 表示跌到 0 也不會；整戶已經低於提醒線為 null
 * @param warnPrice        跌破這個價格到提醒線；跌到 0 也不會或已經低於為 null
 * @param callDropPercent  只有它跌，跌多少 % 到追繳線（規則同上）
 * @param callPrice        跌破這個價格到追繳線（規則同上）
 */
public record StockTrigger(String code, String label, long shares, BigDecimal price, BigDecimal warnDropPercent,
		BigDecimal warnPrice, BigDecimal callDropPercent, BigDecimal callPrice) {

	/** 這檔跌到 0 也不會讓整戶到追繳線。 */
	public boolean neverCall() {
		return callDropPercent != null && callDropPercent.compareTo(BigDecimal.valueOf(100)) >= 0;
	}

	/** 這檔跌到 0 也不會讓整戶到提醒線。 */
	public boolean neverWarn() {
		return warnDropPercent != null && warnDropPercent.compareTo(BigDecimal.valueOf(100)) >= 0;
	}

}
