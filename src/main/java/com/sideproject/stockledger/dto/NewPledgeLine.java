package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;

/**
 * 新增股票質押時，一檔「還沒記在系統裡的質押股票」（設計文件 2026-11-04-pledged-stocks 4.1、6）。
 * 照買進紀錄一筆買進一列（DR-085）。存檔時記成期初持股（日期＝買進日期、平均成本＝買進價格、不扣任何帳戶的錢），
 * 並設成這筆借款的擔保股數。
 * 代號、股數、價格都空白的列略過（畫面上多出來的空列）。
 *
 * @param date      買進日期（v1.35 以前是質押日期）
 * @param price     買進價格（每股，含手續費；期初持股的平均成本），必填，不帶收盤價（DR-085）
 * @param priceNote 價格旁的說明；v1.35 拿掉「帶入收盤價」後沒有地方會填（保留欄位，之後清理）
 */
public record NewPledgeLine(
		String stockCode,
		Long shares,
		@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
		BigDecimal price,
		String priceNote) {

	public NewPledgeLine {
		stockCode = stockCode == null || stockCode.isBlank() ? null : stockCode.strip().toUpperCase();
	}

	/** 畫面上「＋ 再加一檔」加的空列。 */
	public static NewPledgeLine blank() {
		return new NewPledgeLine(null, null, null, null, null);
	}

	/** 有填任何一個欄位（代號、股數、價格）的列才算數；只有日期的列當成空列。 */
	public boolean filled() {
		return stockCode != null || shares != null || price != null;
	}

}
