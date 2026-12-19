package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 配息資料補齊（DR-093）的解析：已除息的歷史（證交所 TWT49U、櫃買 exDailyQ）與發放日
 * （公開資訊觀測站股利分派公告、證交所 ETF e添富配息清單、櫃買 ETF 訊息中心）。
 * 欄位一律照表頭名稱找；表頭和預期不同就丟例外（記一筆失敗），不猜欄位。
 */
final class DividendScheduleParser {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final Pattern ROW = Pattern.compile("<tr[^>]*>(.*?)</tr>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

	private static final Pattern CELL = Pattern.compile("<t[hd][^>]*>(.*?)</t[hd]>",
			Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

	/** 一筆發放日：代號、除息日（櫃買 ETF 沒有，為 null）、發放日、每股（每單位）現金。 */
	record PayDateNotice(String code, LocalDate exDate, LocalDate payDate, BigDecimal cashPerShare) {
	}

	private DividendScheduleParser() {
	}

	// ---------- 已除息的歷史 ----------

	/** 證交所除權除息計算結果表（TWT49U）：只收「息」；「權息」的權值與息值合在一起分不開，略過。 */
	static List<TwseParser.DividendNotice> parseTwseHistory(String json) {
		JsonNode root = readObject(json);
		if (!"OK".equals(text(root.get("stat")))) {
			throw new IllegalArgumentException("證交所沒有回傳除權除息結果：" + text(root.get("stat")));
		}
		List<String> fields = strings(root.get("fields"));
		int date = indexOf(fields, "資料日期");
		int code = indexOf(fields, "股票代號");
		int name = indexOf(fields, "股票名稱");
		int value = indexOf(fields, "權值+息值");
		int kind = indexOf(fields, "權/息");
		List<TwseParser.DividendNotice> result = new ArrayList<>();
		for (List<String> row : arrays(root.get("data"))) {
			if (row.size() <= Math.max(Math.max(date, code), Math.max(value, kind)) || !"息".equals(row.get(kind))) {
				continue;
			}
			BigDecimal cash = TwseParser.number(row.get(value));
			if (cash != null && cash.signum() > 0) {
				result.add(new TwseParser.DividendNotice(row.get(code).strip(), row.get(name).strip(),
						TwseParser.anyDate(row.get(date)), cash, null));
			}
		}
		return result;
	}

	/** 櫃買除權除息計算結果表（exDailyQ）：權值、息值本來就分開，收息值大於 0 的。 */
	static List<TwseParser.DividendNotice> parseTpexHistory(String json) {
		JsonNode root = readObject(json);
		JsonNode tables = root.get("tables");
		if (tables == null || !tables.isArray()) {
			throw new IllegalArgumentException("櫃買中心沒有回傳除權除息結果");
		}
		if (tables.isEmpty()) {
			return List.of();
		}
		JsonNode table = tables.get(0);
		List<String> fields = strings(table.get("fields"));
		int date = indexOf(fields, "除權息日期");
		int code = indexOf(fields, "代號");
		int name = indexOf(fields, "名稱");
		int cashIndex = indexOf(fields, "息值");
		List<TwseParser.DividendNotice> result = new ArrayList<>();
		for (List<String> row : arrays(table.get("data"))) {
			if (row.size() <= Math.max(Math.max(date, code), cashIndex)) {
				continue;
			}
			String c = row.get(code).strip();
			BigDecimal cash = TwseParser.number(row.get(cashIndex));
			if (TwseParser.supportedTpexCode(c) && cash != null && cash.signum() > 0) {
				result.add(new TwseParser.DividendNotice(c, row.get(name).strip(), TwseParser.anyDate(row.get(date)),
						cash, null));
			}
		}
		return result;
	}

	// ---------- 發放日 ----------

	/**
	 * 公開資訊觀測站「公司股利分派公告資料彙總表」（t108sb27）：表頭兩層，現金股利底下依序是盈餘分配的現金、
	 * 公積發放的現金、特別股、除息交易日、現金股利發放日。每股現金＝前兩欄相加（特別股另計，不收）。
	 */
	static List<PayDateNotice> parseMopsPayDates(String html) {
		List<List<String>> rows = htmlRows(html);
		int top = -1;
		for (int i = 0; i < rows.size(); i++) {
			if (!rows.get(i).isEmpty() && "公司代號".equals(rows.get(i).get(0))) {
				top = i;
				break;
			}
		}
		if (top < 0 || top + 1 >= rows.size()) {
			throw new IllegalArgumentException("公開資訊觀測站回傳的表格沒有表頭");
		}
		List<String> first = rows.get(top);
		List<String> second = rows.get(top + 1);
		// 第一層的「股票股利」「現金股利」各展開成第二層的 3、5 欄
		if (first.size() < 6 || !"股票股利".equals(first.get(4)) || !"現金股利".equals(first.get(5))
				|| second.size() < 8 || !"除息交易日".equals(second.get(6)) || !"現金股利發放日".equals(second.get(7))) {
			throw new IllegalArgumentException("公開資訊觀測站股利分派公告的表頭和預期不同");
		}
		List<PayDateNotice> result = new ArrayList<>();
		for (List<String> row : rows.subList(top + 2, rows.size())) {
			if (row.size() < 12 || row.get(0).isBlank() || "公司代號".equals(row.get(0))) {
				continue;
			}
			LocalDate exDate = dateOrNull(row.get(10));
			LocalDate payDate = dateOrNull(row.get(11));
			BigDecimal cash = add(TwseParser.number(row.get(7)), TwseParser.number(row.get(8)));
			if (exDate != null && payDate != null && cash != null && cash.signum() > 0) {
				result.add(new PayDateNotice(row.get(0).strip(), exDate, payDate, cash));
			}
		}
		return result;
	}

	/**
	 * 公開資訊觀測站股利分派公告的「普通股每股面額」（最後一欄，例如「新台幣10.0000元」），二代健保用（DR-097）。
	 * 找不到這一欄（網站改版）回傳空的，不擋發放日（面額照預設 10 元）；認不出來的列略過，同一檔以表格裡後面的為準。
	 */
	static Map<String, BigDecimal> parseMopsParValues(String html) {
		List<List<String>> rows = htmlRows(html);
		int top = -1;
		for (int i = 0; i < rows.size(); i++) {
			if (!rows.get(i).isEmpty() && "公司代號".equals(rows.get(i).get(0))) {
				top = i;
				break;
			}
		}
		Map<String, BigDecimal> result = new LinkedHashMap<>();
		if (top < 0 || top + 1 >= rows.size() || !"普通股每股面額".equals(rows.get(top).get(rows.get(top).size() - 1))) {
			return result;
		}
		for (List<String> row : rows.subList(top + 2, rows.size())) {
			if (row.size() < 19 || row.get(0).isBlank() || "公司代號".equals(row.get(0))) {
				continue;
			}
			BigDecimal par = parValue(row.get(18));
			if (par != null) {
				result.put(row.get(0).strip(), par);
			}
		}
		return result;
	}

	/** 「新台幣10.0000元」→ 10；不是這個樣子就 null。 */
	static BigDecimal parValue(String text) {
		String t = text == null ? "" : text.replace("新台幣", "").replace("元", "").replace(",", "").strip();
		try {
			BigDecimal v = new BigDecimal(t);
			return v.signum() > 0 ? v.stripTrailingZeros() : null;
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	/** 證交所 ETF e添富配息清單：除息交易日、收益分配發放日、每單位金額（還沒決定時空白）。 */
	static List<PayDateNotice> parseTwseEtfPayDates(String html) {
		List<List<String>> rows = htmlRows(html);
		if (rows.isEmpty()) {
			throw new IllegalArgumentException("證交所 ETF 配息清單沒有表格");
		}
		List<String> header = rows.get(0);
		int code = indexOf(header, "證券代號");
		int ex = indexOf(header, "除息交易日");
		int pay = indexOf(header, "收益分配發放日");
		int amount = indexOfPrefix(header, "收益分配金額");
		List<PayDateNotice> result = new ArrayList<>();
		for (List<String> row : rows.subList(1, rows.size())) {
			if (row.size() <= Math.max(Math.max(code, ex), Math.max(pay, amount))) {
				continue;
			}
			LocalDate exDate = dateOrNull(row.get(ex));
			LocalDate payDate = dateOrNull(row.get(pay));
			if (exDate != null && payDate != null) {
				result.add(new PayDateNotice(row.get(code).strip(), exDate, payDate, TwseParser.number(row.get(amount))));
			}
		}
		return result;
	}

	/** 櫃買 ETF 訊息中心單一 ETF（api/etfProduct）：dividend 是最近幾次的發放日與每單位金額，沒有除息日。 */
	static List<PayDateNotice> parseTpexEtfPayDates(String code, String json) {
		JsonNode root = readObject(json);
		JsonNode list = root.get("dividend");
		List<PayDateNotice> result = new ArrayList<>();
		if (list == null || !list.isArray()) {
			return result;
		}
		for (JsonNode d : list) {
			LocalDate payDate = dateOrNull(text(d.get("date")));
			BigDecimal cash = TwseParser.number(text(d.get("count")));
			if (payDate != null && cash != null && cash.signum() > 0) {
				result.add(new PayDateNotice(code, null, payDate, cash));
			}
		}
		return result;
	}

	// ---------- 共用 ----------

	/** HTML 表格的每一列（th、td 都算一格），去掉標籤與 &nbsp;。 */
	static List<List<String>> htmlRows(String html) {
		List<List<String>> rows = new ArrayList<>();
		Matcher r = ROW.matcher(html == null ? "" : html);
		while (r.find()) {
			List<String> cells = new ArrayList<>();
			Matcher c = CELL.matcher(r.group(1));
			while (c.find()) {
				cells.add(c.group(1).replaceAll("<[^>]*>", " ").replace("&nbsp;", " ").replace("&amp;", "&")
					.replaceAll("\\s+", " ").strip());
			}
			rows.add(cells);
		}
		return rows;
	}

	private static LocalDate dateOrNull(String value) {
		if (value == null || value.replaceAll("[^0-9]", "").length() < 6) {
			return null;
		}
		try {
			return TwseParser.anyDate(value);
		}
		catch (IllegalArgumentException ex) {
			return null;
		}
	}

	private static BigDecimal add(BigDecimal a, BigDecimal b) {
		if (a == null) {
			return b;
		}
		return b == null ? a : a.add(b);
	}

	private static int indexOf(List<String> fields, String name) {
		int i = fields.indexOf(name);
		if (i < 0) {
			throw new IllegalArgumentException("找不到欄位：" + name);
		}
		return i;
	}

	private static int indexOfPrefix(List<String> fields, String prefix) {
		for (int i = 0; i < fields.size(); i++) {
			if (fields.get(i).startsWith(prefix)) {
				return i;
			}
		}
		throw new IllegalArgumentException("找不到欄位：" + prefix);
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

	private static String text(JsonNode node) {
		return node == null || node.isNull() ? null : node.asString();
	}

	private static List<String> strings(JsonNode array) {
		List<String> result = new ArrayList<>();
		if (array != null && array.isArray()) {
			array.forEach(n -> result.add(n.asString()));
		}
		return result;
	}

	private static List<List<String>> arrays(JsonNode data) {
		List<List<String>> result = new ArrayList<>();
		if (data != null && data.isArray()) {
			for (JsonNode row : data) {
				if (row.isArray()) {
					result.add(strings(row));
				}
			}
		}
		return result;
	}

}
