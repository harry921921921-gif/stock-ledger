package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

import com.sideproject.stockledger.calculator.SplitRatioCalculator;
import com.sideproject.stockledger.entity.SplitKind;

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

	/**
	 * 證交所網站「每日收盤行情」MI_INDEX（DR-070）：日期在最外層 date（西元 yyyyMMdd），
	 * 標題含「每日收盤行情」的那張表每列：第 1 欄代號、第 2 欄名稱、第 9 欄收盤價（沒成交是「--」，close 為 null）。
	 * stat 不是 OK 或找不到那張表就丟例外（不帶日期查詢一定有最新一個交易日，查不到就是出問題），由呼叫端記失敗紀錄。
	 */
	static List<DailyQuote> parseDailyQuotes(String json) {
		JsonNode root;
		try {
			root = JSON.readTree(json);
		}
		catch (JacksonException ex) {
			throw new IllegalArgumentException("回應不是 JSON", ex);
		}
		if (root == null || !root.isObject() || !"OK".equals(text(root, "stat"))) {
			throw new IllegalArgumentException("證交所沒有回傳收盤行情：" + (root == null ? null : text(root, "stat")));
		}
		LocalDate date = basicDate(text(root, "date"));
		JsonNode table = null;
		JsonNode tables = root.get("tables");
		if (tables != null && tables.isArray()) {
			for (JsonNode t : tables) {
				String title = text(t, "title");
				if (title != null && title.contains("每日收盤行情") && t.get("data") != null && t.get("data").isArray()) {
					table = t;
					break;
				}
			}
		}
		if (table == null) {
			throw new IllegalArgumentException("回應裡找不到「每日收盤行情」");
		}
		List<DailyQuote> result = new ArrayList<>();
		for (JsonNode row : table.get("data")) {
			if (!row.isArray() || row.size() < 9) {
				continue;
			}
			result.add(new DailyQuote(row.get(0).asString().strip(), row.get(1).asString().strip(), date,
					number(row.get(8).asString())));
		}
		return result;
	}

	/**
	 * 帶日期查的每日收盤行情（DR-083 開機補抓）：查到國定假日，證交所 stat 回「很抱歉，沒有符合條件的資料!」（2026-12-15 實測），
	 * 那天沒有收盤價、回空清單，不算錯誤；其他照 {@link #parseDailyQuotes}。
	 */
	static List<DailyQuote> parseDailyQuotesOn(String json) {
		try {
			JsonNode root = JSON.readTree(json);
			String stat = root == null ? null : text(root, "stat");
			if (stat != null && stat.contains("沒有符合條件的資料")) {
				return List.of();
			}
		}
		catch (JacksonException ex) {
			throw new IllegalArgumentException("回應不是 JSON", ex);
		}
		return parseDailyQuotes(json);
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
				result.add(new DailyQuote(code, null, rocDate(row.get(0).asString().strip().replace("/", "")), close));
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
	 * 櫃買中心網站「上櫃股票每日收盤行情」（DR-070，取代 OpenAPI tpex_mainboard_daily_close_quotes）：stat 是 ok、日期在最外層 date（西元），
	 * tables[0].data 每列第 1 欄代號、第 2 欄名稱、第 3 欄收盤價。只收一般股票與 ETF（代號 4 碼數字或 00 開頭，DR-049），
	 * 權證、ETN、特別股等其他商品略過；收盤價不是數字（沒成交，例如「----」）時 close 為 null；今天的表是空的（還沒公布、休市）回空清單。
	 */
	static List<DailyQuote> parseTpexDailyQuotes(String json) {
		JsonNode root;
		try {
			root = JSON.readTree(json);
		}
		catch (JacksonException ex) {
			throw new IllegalArgumentException("回應不是 JSON", ex);
		}
		if (root == null || !root.isObject() || !"ok".equalsIgnoreCase(text(root, "stat"))) {
			throw new IllegalArgumentException("櫃買中心沒有回傳收盤行情：" + (root == null ? null : text(root, "stat")));
		}
		LocalDate date = basicDate(text(root, "date"));
		List<DailyQuote> result = new ArrayList<>();
		JsonNode tables = root.get("tables");
		// 還沒公布或休市：今天的表是空的，回空清單（不寫入）
		if (tables == null || !tables.isArray() || tables.isEmpty() || tables.get(0).get("data") == null
				|| !tables.get(0).get("data").isArray()) {
			return result;
		}
		for (JsonNode row : tables.get(0).get("data")) {
			if (!row.isArray() || row.size() < 3) {
				continue;
			}
			String code = row.get(0).asString().strip();
			if (supportedTpexCode(code)) {
				result.add(new DailyQuote(code, row.get(1).asString().strip(), date, number(row.get(2).asString())));
			}
		}
		return result;
	}

	/**
	 * 分割或面額變更公告的一列（DR-072）。比例＝分割後股數 ÷ 分割前股數。
	 *
	 * @param haltDate 停止買賣日；恢復買賣參考價表沒有，為 null
	 * @param ratioFromPrices 比例是用「停止前收盤 ÷ 參考價」算的（不是公告上的數字）
	 */
	record SplitNotice(String code, LocalDate haltDate, LocalDate resumeDate, SplitKind kind, BigDecimal ratio,
			boolean ratioFromPrices) {
	}

	/** 證交所「ETF 分割（反分割）預告表」TWTC9U：停止買賣日期、代號、名稱、分割或反分割、恢復買賣日期、比率。 */
	static List<SplitNotice> parseTwseEtfSplitNotices(String json) {
		List<SplitNotice> result = new ArrayList<>();
		for (JsonNode row : twseRows(json)) {
			if (row.size() < 6) {
				continue;
			}
			BigDecimal ratio = number(row.get(5).asString());
			if (ratio == null || ratio.signum() <= 0) {
				continue;
			}
			result.add(new SplitNotice(row.get(1).asString().strip(), anyDate(row.get(0).asString()),
					anyDate(row.get(4).asString()), kindOf(row.get(3).asString(), ratio), ratio, false));
		}
		return result;
	}

	/**
	 * 證交所「ETF 分割（反分割）恢復買賣參考價格」TWTCAU：恢復買賣日期、代號、名稱、分割或反分割（可能是空字串）、
	 * 停止前收盤、參考價。比例用 {@link SplitRatioCalculator#fromPrices} 推算，算不出來的列略過。
	 */
	static List<SplitNotice> parseTwseEtfSplitResults(String json) {
		List<SplitNotice> result = new ArrayList<>();
		for (JsonNode row : twseRows(json)) {
			if (row.size() < 6) {
				continue;
			}
			addComputed(result, row.get(1).asString(), row.get(0).asString(), row.get(4).asString(),
					row.get(5).asString());
		}
		return result;
	}

	/** 證交所「變更股票面額預告表」TWTB7U：停止買賣日期、代號、名稱、恢復買賣日期、換股率（變更前面額 ÷ 變更後面額）。 */
	static List<SplitNotice> parseTwseParChangeNotices(String json) {
		List<SplitNotice> result = new ArrayList<>();
		for (JsonNode row : twseRows(json)) {
			if (row.size() < 5) {
				continue;
			}
			BigDecimal ratio = number(row.get(4).asString());
			if (ratio == null || ratio.signum() <= 0) {
				continue;
			}
			result.add(new SplitNotice(row.get(1).asString().strip(), anyDate(row.get(0).asString()),
					anyDate(row.get(3).asString()), SplitKind.PAR_CHANGE, ratio, false));
		}
		return result;
	}

	/** 櫃買中心「ETF 分割預告表」：tables[0].data 每列代號、名稱、停止買賣日期、ETF分割率、前淨值、後淨值、恢復買賣日期。 */
	static List<SplitNotice> parseTpexEtfSplitNotices(String json) {
		List<SplitNotice> result = new ArrayList<>();
		for (JsonNode row : tpexRows(json)) {
			if (row.size() < 7) {
				continue;
			}
			BigDecimal ratio = number(row.get(3).asString());
			if (ratio == null || ratio.signum() <= 0) {
				continue;
			}
			result.add(new SplitNotice(row.get(0).asString().strip(), anyDate(row.get(2).asString()),
					anyDate(row.get(6).asString()), kindOf("", ratio), ratio, false));
		}
		return result;
	}

	/** 櫃買中心「ETF 分割恢復買賣參考價」：tables[0].data 每列恢復買賣日期、代號、名稱、最後交易日收盤、參考價。 */
	static List<SplitNotice> parseTpexEtfSplitResults(String json) {
		List<SplitNotice> result = new ArrayList<>();
		for (JsonNode row : tpexRows(json)) {
			if (row.size() < 5) {
				continue;
			}
			addComputed(result, row.get(1).asString(), row.get(0).asString(), row.get(3).asString(),
					row.get(4).asString());
		}
		return result;
	}

	private static void addComputed(List<SplitNotice> result, String code, String resume, String close,
			String reference) {
		BigDecimal before = number(close);
		BigDecimal ref = number(reference);
		if (before == null || ref == null) {
			return;
		}
		SplitRatioCalculator.fromPrices(before, ref)
			.ifPresent(ratio -> result.add(new SplitNotice(code.strip(), null, anyDate(resume), kindOf("", ratio),
					ratio, true)));
	}

	/** 「反分割」或比例小於 1 是反分割，其他是分割。 */
	private static SplitKind kindOf(String label, BigDecimal ratio) {
		return "反分割".equals(label == null ? null : label.strip()) || ratio.compareTo(BigDecimal.ONE) < 0
				? SplitKind.REVERSE_SPLIT : SplitKind.SPLIT;
	}

	/** 證交所網站報表：stat 不是 OK 丟例外；沒有 data 回空。 */
	private static List<JsonNode> twseRows(String json) {
		JsonNode root = readObject(json);
		if (!"OK".equals(text(root, "stat"))) {
			throw new IllegalArgumentException("證交所沒有回傳公告：" + text(root, "stat"));
		}
		return arrayRows(root.get("data"));
	}

	/** 櫃買中心網站報表：stat 不是 ok 丟例外；tables[0].data 沒有資料回空。 */
	private static List<JsonNode> tpexRows(String json) {
		JsonNode root = readObject(json);
		if (!"ok".equalsIgnoreCase(text(root, "stat"))) {
			throw new IllegalArgumentException("櫃買中心沒有回傳公告：" + text(root, "stat"));
		}
		JsonNode tables = root.get("tables");
		if (tables == null || !tables.isArray() || tables.isEmpty()) {
			return List.of();
		}
		return arrayRows(tables.get(0).get("data"));
	}

	private static JsonNode readObject(String json) {
		JsonNode root;
		try {
			root = JSON.readTree(json);
		}
		catch (JacksonException ex) {
			throw new IllegalArgumentException("回應不是 JSON", ex);
		}
		if (root == null || !root.isObject()) {
			throw new IllegalArgumentException("回應不是物件");
		}
		return root;
	}

	private static List<JsonNode> arrayRows(JsonNode data) {
		List<JsonNode> rows = new ArrayList<>();
		if (data != null && data.isArray()) {
			for (JsonNode row : data) {
				if (row.isArray()) {
					rows.add(row);
				}
			}
		}
		return rows;
	}

	/** 民國（115/11/17、1151117）或西元（2026/11/17、20261117）日期：只看數字，8 碼是西元，其他是民國。 */
	static LocalDate anyDate(String value) {
		String digits = value == null ? "" : value.replaceAll("[^0-9]", "");
		return digits.length() == 8 ? basicDate(digits) : rocDate(digits);
	}

	/** 西元 yyyyMMdd（每日收盤行情最外層的 date）。 */
	private static LocalDate basicDate(String value) {
		try {
			return LocalDate.parse(String.valueOf(value), DateTimeFormatter.BASIC_ISO_DATE);
		}
		catch (DateTimeParseException ex) {
			throw new IllegalArgumentException("日期格式不對：" + value, ex);
		}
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
				result.add(new DailyQuote(code, null, rocDate(row.get(0).asString().strip().replace("/", "")), close));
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
