package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 解析證交所 OpenAPI 的回應（spec 7.1、DR-004、DR-024）。只轉換格式，不判斷要不要寫入。
 * <ul>
 * <li>日期是民國年：1151021 ＝ 2026-10-21（年份 3 位或 2 位）。</li>
 * <li>數字可能有千分位逗號；空白、「--」代表沒有資料。</li>
 * </ul>
 */
final class TwseParser {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final int ROC_OFFSET = 1911;

	private TwseParser() {
	}

	/** 一檔股票一天的收盤資料；沒成交時 close 為 null。 */
	record DailyQuote(String code, String name, LocalDate date, BigDecimal close) {
	}

	/** 一筆除權除息預告；還沒公告的金額為 null。 */
	record DividendNotice(String code, String name, LocalDate exDate, BigDecimal cashPerShare, BigDecimal stockRatio) {
	}

	/** STOCK_DAY_ALL。 */
	static List<DailyQuote> parseDailyQuotes(String json) {
		List<DailyQuote> result = new ArrayList<>();
		for (JsonNode row : rows(json)) {
			result.add(new DailyQuote(text(row, "Code"), text(row, "Name"), rocDate(text(row, "Date")),
					number(text(row, "ClosingPrice"))));
		}
		return result;
	}

	/** STOCK_DAY（個股月資料）：stat 不是 OK 回空；收盤價（第 7 欄）不是數字的日子略過。 */
	static List<DailyQuote> parseMonthlyQuotes(String code, String json) {
		JsonNode root;
		try {
			root = JSON.readTree(json);
		}
		catch (JacksonException ex) {
			throw new IllegalArgumentException("回應不是 JSON", ex);
		}
		List<DailyQuote> result = new ArrayList<>();
		if (root == null || !"OK".equals(text(root, "stat")) || root.get("data") == null
				|| !root.get("data").isArray()) {
			return result;
		}
		for (JsonNode row : root.get("data")) {
			if (!row.isArray() || row.size() < 7) {
				continue;
			}
			BigDecimal close = number(row.get(6).asString());
			if (close == null) {
				continue;
			}
			try {
				result.add(new DailyQuote(code, null, rocDate(row.get(0).asString().replace("/", "")), close));
			}
			catch (IllegalArgumentException ex) {
				// 日期壞掉的那一列略過，不影響整個月
			}
		}
		return result;
	}

	/** TWT48U_ALL。 */
	static List<DividendNotice> parseDividendNotices(String json) {
		List<DividendNotice> result = new ArrayList<>();
		for (JsonNode row : rows(json)) {
			result.add(new DividendNotice(text(row, "Code"), text(row, "Name"), rocDate(text(row, "Date")),
					number(text(row, "CashDividend")), number(text(row, "StockDividendRatio"))));
		}
		return result;
	}

	/**
	 * 櫃買中心 tpex_mainboard_daily_close_quotes（DR-049）：只收一般股票與 ETF（代號 4 碼數字或 00 開頭），
	 * 權證、可轉債等其他商品略過；收盤價不是數字（沒成交，例如「----」）時 close 為 null。
	 */
	static List<DailyQuote> parseTpexDailyQuotes(String json) {
		List<DailyQuote> result = new ArrayList<>();
		for (JsonNode row : rows(json)) {
			String code = text(row, "SecuritiesCompanyCode");
			if (supportedTpexCode(code)) {
				result.add(new DailyQuote(code, text(row, "CompanyName"), rocDate(text(row, "Date")),
						number(text(row, "Close"))));
			}
		}
		return result;
	}

	/**
	 * 櫃買中心「個股日成交資訊」（DR-049）：tables[0].data 每列第 7 欄是收盤價（和證交所 STOCK_DAY 一樣），
	 * 不是數字或日期壞掉的列略過；沒有資料回空。
	 */
	static List<DailyQuote> parseTpexMonthlyQuotes(String code, String json) {
		JsonNode root;
		try {
			root = JSON.readTree(json);
		}
		catch (JacksonException ex) {
			throw new IllegalArgumentException("回應不是 JSON", ex);
		}
		List<DailyQuote> result = new ArrayList<>();
		JsonNode tables = root == null ? null : root.get("tables");
		if (tables == null || !tables.isArray() || tables.isEmpty() || tables.get(0).get("data") == null
				|| !tables.get(0).get("data").isArray()) {
			return result;
		}
		for (JsonNode row : tables.get(0).get("data")) {
			if (!row.isArray() || row.size() < 7) {
				continue;
			}
			BigDecimal close = number(row.get(6).asString());
			if (close == null) {
				continue;
			}
			try {
				result.add(new DailyQuote(code, null, rocDate(row.get(0).asString().replace("/", "")), close));
			}
			catch (IllegalArgumentException ex) {
				// 日期壞掉的那一列略過
			}
		}
		return result;
	}

	/** 櫃買中心 tpex_exright_prepost（DR-049）：代號規則同上。 */
	static List<DividendNotice> parseTpexDividendNotices(String json) {
		List<DividendNotice> result = new ArrayList<>();
		for (JsonNode row : rows(json)) {
			String code = text(row, "SecuritiesCompanyCode");
			if (supportedTpexCode(code)) {
				result.add(new DividendNotice(code, text(row, "CompanyName"), rocDate(text(row, "ExRrightsExDividendDate")),
						number(text(row, "CashDividend")), number(text(row, "StockDividendRatio"))));
			}
		}
		return result;
	}

	/** 上櫃只支援一般股票、ETF、債券 ETF（DR-049）：代號 4 碼數字，或 00 開頭（例如 009815、00411A）。 */
	static boolean supportedTpexCode(String code) {
		return code != null && (code.matches("\\d{4}") || code.startsWith("00"));
	}

	/** 民國年日期（yyyMMdd 或 yyMMdd）。 */
	static LocalDate rocDate(String value) {
		if (value == null || !value.matches("\\d{6,7}")) {
			throw new IllegalArgumentException("日期格式不對：" + value);
		}
		int split = value.length() - 4;
		try {
			return LocalDate.of(Integer.parseInt(value.substring(0, split)) + ROC_OFFSET,
					Integer.parseInt(value.substring(split, split + 2)), Integer.parseInt(value.substring(split + 2)));
		}
		catch (DateTimeException ex) {
			throw new IllegalArgumentException("日期不存在：" + value, ex);
		}
	}

	/** 去掉千分位；空白、「--」、「-」回傳 null。 */
	static BigDecimal number(String value) {
		if (value == null) {
			return null;
		}
		String cleaned = value.replace(",", "").strip();
		if (cleaned.isEmpty() || cleaned.chars().allMatch(c -> c == '-')) {
			return null;
		}
		try {
			return new BigDecimal(cleaned);
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	private static Iterable<JsonNode> rows(String json) {
		JsonNode root;
		try {
			root = JSON.readTree(json);
		}
		catch (JacksonException ex) {
			throw new IllegalArgumentException("回應不是 JSON", ex);
		}
		if (root == null || !root.isArray()) {
			throw new IllegalArgumentException("回應不是陣列");
		}
		return root;
	}

	private static String text(JsonNode row, String field) {
		JsonNode node = row.get(field);
		return node == null || node.isNull() ? null : node.asString();
	}

}
