package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

/** 解析證交所 OpenAPI 的回應（格式依 2026-10-23 實際抓到的資料）。 */
class TwseParserTest {

	/** 證交所網站「每日收盤行情」MI_INDEX（DR-070，格式依 2026-11-23 實際抓到的資料；前面還有指數等其他表）。 */
	static final String DAILY = """
			{"tables":[
			{"title":"115年10月21日 價格指數(臺灣證券交易所)","fields":["指數","收盤指數"],"data":[["發行量加權股價指數","36,033.29"]]},
			{"title":"115年10月21日 每日收盤行情(全部(不含權證、牛熊證、可展延牛熊證))","fields":["證券代號","證券名稱","成交股數","成交筆數","成交金額","開盤價","最高價","最低價","收盤價","漲跌(+/-)","漲跌價差","最後揭示買價","最後揭示買量","最後揭示賣價","最後揭示賣量","本益比"],"data":[
			["0056","元大高股息","54,408,829","34,359","3,184,917,786","58.15","58.75","58.15","58.75","<p style= color:red>+</p>","1.30","58.70","10","58.75","20","0.00"],
			["2330","台積電","27,095,005","101,401","65,515,856,247","2,425.00","2,435.00","2,400.00","2,420.00","<p style= color:red>+</p>","15.00","2,415.00","5","2,420.00","9","20.36"],
			["9999","沒成交","0","0","0","--","--","--","--","<p> </p>","0.00","7.61","3","7.69","10","0.00"]
			]}],
			"params":{"response":"json","type":"ALLBUT0999","date":"20261021"},"stat":"OK","date":"20261021"}
			""";

	static final String MONTHLY = """
			{"stat":"OK","date":"20260701","title":"115年07月 00646 元大S&P500       各日成交資訊","fields":["日期","成交股數","成交金額","開盤價","最高價","最低價","收盤價","漲跌價差","成交筆數","註記"],"data":[["115/07/27","2,555,126","194,255,606","76.00","76.20","75.80","76.20","+0.70","3,844",""],["115/07/28","11,632,330","875,670,735","75.40","75.50","75.15","75.15","-1.05","4,829",""],["115/07/29","0","0","--","--","--","--","0","0",""]]}
			""";

	/** 帶日期查到國定假日：證交所回「沒有符合條件的資料」，當成那天沒有收盤價（空清單），不是錯誤（DR-083）。 */
	@Test
	void dailyQuotesNoDataDayIsEmpty() {
		assertThat(TwseParser.parseDailyQuotesOn("{\"stat\":\"很抱歉，沒有符合條件的資料!\",\"type\":\"ALLBUT0999\"}")).isEmpty();
		assertThat(TwseParser.parseDailyQuotesOn(DAILY)).hasSize(3);
		assertThatThrownBy(() -> TwseParser.parseDailyQuotesOn("{\"stat\":\"查詢日期大於今日\"}"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void parsesMonthlyQuotes() {
		List<TwseParser.DailyQuote> quotes = TwseParser.parseMonthlyQuotes("00646", MONTHLY);

		assertThat(quotes).hasSize(2);
		assertThat(quotes.get(1).date()).isEqualTo(LocalDate.of(2026, 7, 28));
		assertThat(quotes.get(1).close()).isEqualByComparingTo("75.15");
		assertThat(quotes.get(1).code()).isEqualTo("00646");
	}

	@Test
	void monthlyNotOkIsEmpty() {
		assertThat(TwseParser.parseMonthlyQuotes("0000", "{\"stat\":\"很抱歉，沒有符合條件的資料!\"}")).isEmpty();
	}

	@Test
	void monthlySkipsMalformedDateRow() {
		String json = "{\"stat\":\"OK\",\"data\":[[\"abc\",\"1\",\"1\",\"1\",\"1\",\"1\",\"9.00\",\"0\",\"1\",\"\"],"
				+ "[\"115/07/28\",\"1\",\"1\",\"1\",\"1\",\"1\",\"75.15\",\"0\",\"1\",\"\"]]}";

		assertThat(TwseParser.parseMonthlyQuotes("0056", json)).hasSize(1);
	}

	static final String DIVIDENDS = """
			[
			{"Date":"1151022","Code":"0056","Name":"元大高股息","Exdividend":"息","StockDividendRatio":"","SubscriptionRatio":"","SubscriptionPricePerShare":"","CashDividend":"1.720000","SharesOffered":"","SharesEmpOwner":"","SharesholderOwner":"","StockHoldingRatio":""},
			{"Date":"1151106","Code":"00400A","Name":"主動國泰動能高息","Exdividend":"息","StockDividendRatio":"","SubscriptionRatio":"","SubscriptionPricePerShare":"","CashDividend":"","SharesOffered":"","SharesEmpOwner":"","SharesholderOwner":"","StockHoldingRatio":""}
			]
			""";

	@Test
	void rocDate() {
		assertThat(TwseParser.rocDate("1151021")).isEqualTo(LocalDate.of(2026, 10, 21));
		assertThat(TwseParser.rocDate("991231")).isEqualTo(LocalDate.of(2010, 12, 31));
		assertThatThrownBy(() -> TwseParser.rocDate("abc")).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void dailyQuotes() {
		List<TwseParser.DailyQuote> quotes = TwseParser.parseDailyQuotes(DAILY);

		assertThat(quotes).hasSize(3);
		assertThat(quotes.get(0)).isEqualTo(new TwseParser.DailyQuote("0056", "元大高股息", LocalDate.of(2026, 10, 21),
				new java.math.BigDecimal("58.75")));
		// 千分位逗號要去掉
		assertThat(quotes.get(1).close()).isEqualByComparingTo("2420");
		// 沒成交（--）收盤價是空的
		assertThat(quotes.get(2).close()).isNull();
	}

	@Test
	void dividendNotices() {
		List<TwseParser.DividendNotice> notices = TwseParser.parseDividendNotices(DIVIDENDS);

		assertThat(notices).hasSize(2);
		assertThat(notices.get(0).exDate()).isEqualTo(LocalDate.of(2026, 10, 22));
		assertThat(notices.get(0).cashPerShare()).isEqualByComparingTo("1.72");
		assertThat(notices.get(0).stockRatio()).isNull();
		// 還沒公告金額
		assertThat(notices.get(1).cashPerShare()).isNull();
	}

	@Test
	void badJsonThrows() {
		assertThatThrownBy(() -> TwseParser.parseDailyQuotes("<html>302 Found</html>"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	/** 每日收盤行情 stat 不是 OK、或沒有「每日收盤行情」那張表：丟例外，呼叫端記失敗紀錄（DR-070）。 */
	@Test
	void dailyQuotesNotOkOrMissingTableThrows() {
		assertThatThrownBy(() -> TwseParser.parseDailyQuotes("{\"stat\":\"很抱歉，沒有符合條件的資料!\"}"))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("很抱歉");
		assertThatThrownBy(() -> TwseParser.parseDailyQuotes(
				"{\"stat\":\"OK\",\"date\":\"20261021\",\"tables\":[{\"title\":\"價格指數\",\"data\":[]}]}"))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("每日收盤行情");
	}


	// ---------- 上櫃（櫃買中心 OpenAPI，DR-049） ----------

	/**
	 * 櫃買中心網站「上櫃股票每日收盤行情」（DR-070，格式照 2026-11-23 實際回應）：009815、00411A、一般股票 6488；
	 * 權證 70 開頭、5 碼數字、ETN（020 開頭）、特別股（8349A）不收。
	 */
	static final String TPEX_DAILY = """
			{"tables":[{"title":"上櫃股票每日收盤行情(不含定價)","date":"115/11/19","category":"所有證券(不含權證、牛熊證)","totalCount":8,
			"fields":["代號","名稱","收盤 ","漲跌","開盤 ","最高 ","最低"],"data":[
			["009815","大華美國MAG7+","11.02","+0.05","11.00","11.05","10.98"],
			["00411A","主動統一前沿科技","8.63","-0.06","8.70","8.70","8.60"],
			["6488","環球晶","1,050.00","+19.00","1,040.00","1,055.00","1,035.00"],
			["6547","高端疫苗","----","0.00","----","----","----"],
			["700123","某權證","1.20","0.00","1.20","1.20","1.20"],
			["65471","某可轉債","101.00","0.00","101.00","101.00","101.00"],
			["020001","富邦存股雙十N","20.00","0.00","20.00","20.00","20.00"],
			["8349A","恒耀甲特","50.00","0.00","50.00","50.00","50.00"]
			]}],"date":"20261119","flagField":"","stat":"ok"}
			""";

	/** tpex_exright_prepost（欄位照 2026-11-19 實際回應）。 */
	static final String TPEX_DIVIDENDS = """
			[
			{"ExRrightsExDividendDate":"1151112","SecuritiesCompanyCode":"3680","CompanyName":"家登","ExRrightsExDividend":"除息","StockDividendRatio":"0.00000000","CashDividend":"9.91474560"},
			{"ExRrightsExDividendDate":"1151215","SecuritiesCompanyCode":"009815","CompanyName":"大華美國MAG7+","ExRrightsExDividend":"除息","StockDividendRatio":"","CashDividend":""},
			{"ExRrightsExDividendDate":"1151201","SecuritiesCompanyCode":"700123","CompanyName":"某權證","CashDividend":"1.0"}
			]
			""";

	@Test
	void tpexDailyQuotesKeepOnlyStocksAndEtfs() {
		List<TwseParser.DailyQuote> quotes = TwseParser.parseTpexDailyQuotes(TPEX_DAILY);

		assertThat(quotes).extracting(TwseParser.DailyQuote::code).containsExactly("009815", "00411A", "6488", "6547");
		assertThat(quotes.get(0).date()).isEqualTo(LocalDate.of(2026, 11, 19));
		assertThat(quotes.get(0).name()).isEqualTo("大華美國MAG7+");
		assertThat(quotes.get(0).close()).isEqualByComparingTo("11.02");
		assertThat(quotes.get(2).close()).isEqualByComparingTo("1050");
		assertThat(quotes.get(3).close()).isNull();
	}

	/** 今天還沒公布或休市：表是空的，回空清單；stat 不是 ok 丟例外（DR-070）。 */
	@Test
	void tpexDailyEmptyTableOrNotOk() {
		assertThat(TwseParser.parseTpexDailyQuotes(
				"{\"tables\":[{\"title\":\"上櫃股票每日收盤行情\",\"data\":[]}],\"date\":\"20261122\",\"stat\":\"ok\"}")).isEmpty();
		assertThatThrownBy(() -> TwseParser.parseTpexDailyQuotes("{\"stat\":\"error\"}"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void tpexDividendNotices() {
		List<TwseParser.DividendNotice> notices = TwseParser.parseTpexDividendNotices(TPEX_DIVIDENDS);

		assertThat(notices).extracting(TwseParser.DividendNotice::code).containsExactly("3680", "009815");
		assertThat(notices.get(0).exDate()).isEqualTo(LocalDate.of(2026, 11, 12));
		assertThat(notices.get(0).cashPerShare()).isEqualByComparingTo("9.9147456");
		assertThat(notices.get(1).cashPerShare()).isNull();
	}

	/** 民國 99 年（2010）以前的年份只有兩位數，證交所在前面補空白：「 99/12/01」（2026-12-18 實測，DR-102）。 */
	@Test
	void monthlyTwoDigitRocYearWithLeadingSpace() {
		String json = """
				{"stat":"OK","fields":["日期","成交股數","成交金額","開盤價","最高價","最低價","收盤價","漲跌價差","成交筆數","註記"],
				"data":[[" 99/12/01","12,684,432","731,551,429","57.10","58.00","57.10","58.00","+0.90","1,964",""]]}
				""";
		List<TwseParser.DailyQuote> quotes = TwseParser.parseMonthlyQuotes("0050", json);
		assertThat(quotes).hasSize(1);
		assertThat(quotes.get(0).date()).isEqualTo(java.time.LocalDate.of(2010, 12, 1));
		assertThat(quotes.get(0).close()).isEqualByComparingTo("58.00");
	}

}
