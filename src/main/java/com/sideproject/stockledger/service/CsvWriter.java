package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 匯出用的 CSV（DR-067）。純 Java、不依賴 Spring，不另外加套件。
 * <ul>
 * <li>RFC 4180：欄位用逗號分隔、每列以 CRLF 結尾；有逗號、雙引號、換行的用雙引號包起來，裡面的雙引號變兩個。</li>
 * <li>金額照資料庫的數字（不用科學記號、不加千分位）；日期 ISO；日期時間「yyyy-MM-dd HH:mm:ss」；null 是空欄位。</li>
 * <li>文字開頭是 = + - @ Tab CR 的前面加單引號：Excel 打開時才不會當成公式執行（CSV 注入）。管理者匯出全部使用者時，
 * 別人填的名稱、備註也在裡面，不能讓它在管理者的電腦上執行。只有文字欄位會加，數字（負數金額）不受影響。</li>
 * <li>檔案開頭放 BOM：Excel 才會用 UTF-8 讀，中文不亂碼。</li>
 * </ul>
 */
final class CsvWriter {

	static final String BOM = "﻿";

	private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private CsvWriter() {
	}

	/** 一列：每個值轉成欄位，逗號分隔，CRLF 結尾。 */
	static String row(List<?> values) {
		return values.stream().map(CsvWriter::cell).collect(Collectors.joining(",")) + "\r\n";
	}

	/** 一個欄位。 */
	static String cell(Object value) {
		if (value == null) {
			return "";
		}
		if (value instanceof String s) {
			return quote(neutralize(s));
		}
		if (value instanceof BigDecimal d) {
			return d.toPlainString();
		}
		if (value instanceof LocalDateTime t) {
			return t.format(DATE_TIME);
		}
		if (value instanceof Timestamp t) {
			return t.toLocalDateTime().format(DATE_TIME);
		}
		if (value instanceof java.sql.Date d) {
			return d.toLocalDate().toString();
		}
		// 整數、LocalDate、布林等：toString 就是要的寫法；其他型別當文字處理（一樣跳脫）
		if (value instanceof Number || value instanceof Boolean || value instanceof java.time.LocalDate) {
			return value.toString();
		}
		return quote(neutralize(value.toString()));
	}

	private static String neutralize(String s) {
		if (s.isEmpty()) {
			return s;
		}
		char first = s.charAt(0);
		return first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r' ? "'" + s
				: s;
	}

	private static String quote(String s) {
		boolean needs = s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0;
		return needs ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
	}

}
