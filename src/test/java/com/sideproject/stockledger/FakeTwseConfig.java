package com.sideproject.stockledger;

import java.time.LocalDate;
import java.time.YearMonth;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import com.sideproject.stockledger.service.TwseClient;

/** 測試用的假證交所：回傳測試設定好的 JSON，不會真的連網路。 */
@TestConfiguration(proxyBeanMethods = false)
public class FakeTwseConfig {

	@Bean
	@Primary
	FakeTwseClient fakeTwseClient() {
		return new FakeTwseClient();
	}

	public static class FakeTwseClient implements TwseClient {

		// 證交所「每日收盤行情」（MI_INDEX，DR-070）：預設是一天沒有任何股票的空表
		public String daily = "{\"stat\":\"OK\",\"date\":\"20261021\",\"tables\":[{\"title\":\"每日收盤行情\",\"data\":[]}]}";
		public String dividends = "[]";
		public RuntimeException failure;

		@Override
		public String dailyQuotesJson() {
			if (failure != null) {
				throw failure;
			}
			return daily;
		}

		public String monthly = "{}";
		public int monthlyCalls;
		/** 依月份回不同資料（報酬計算機找第一個交易日，DR-102）；沒設定的月份回 monthly。 */
		public final java.util.Map<YearMonth, String> monthlyByMonth = new java.util.HashMap<>();
		public final java.util.List<YearMonth> monthlyRequests = new java.util.ArrayList<>();

		@Override
		public String monthlyQuotesJson(String code, YearMonth month) {
			monthlyCalls++;
			monthlyRequests.add(month);
			if (failure != null) {
				throw failure;
			}
			return monthlyByMonth.getOrDefault(month, monthly);
		}

		// 開機補抓（DR-083）：帶日期的每日收盤行情；沒設定的日子回證交所「查不到」（國定假日）
		public static final String TWSE_NO_DATA = "{\"stat\":\"很抱歉，沒有符合條件的資料!\"}";
		public final java.util.Map<java.time.LocalDate, String> dailyByDate = new java.util.HashMap<>();
		public final java.util.Map<java.time.LocalDate, RuntimeException> dailyFailureOn = new java.util.HashMap<>();
		public final java.util.List<java.time.LocalDate> dailyRequests = new java.util.ArrayList<>();

		@Override
		public String dailyQuotesJson(java.time.LocalDate date) {
			dailyRequests.add(date);
			if (dailyFailureOn.containsKey(date)) {
				throw dailyFailureOn.get(date);
			}
			return dailyByDate.getOrDefault(date, TWSE_NO_DATA);
		}

		@Override
		public String dividendNoticesJson() {
			if (failure != null) {
				throw failure;
			}
			return dividends;
		}

		// 櫃買中心（DR-049）：和證交所分開設定，測試一邊失敗不影響另一邊
		// 櫃買中心「上櫃股票每日收盤行情」（DR-070）：預設是空表
		public static final String TPEX_EMPTY = "{\"tables\":[],\"date\":\"20261021\",\"stat\":\"ok\"}";
		public String tpexDaily = TPEX_EMPTY;
		public String tpexDividends = "[]";
		public RuntimeException tpexFailure;
		public String tpexMonthly = "{}";
		public int tpexMonthlyCalls;
		public final java.util.Map<YearMonth, String> tpexMonthlyByMonth = new java.util.HashMap<>();

		@Override
		public String tpexMonthlyQuotesJson(String code, YearMonth month) {
			tpexMonthlyCalls++;
			monthlyRequests.add(month);
			if (tpexFailure != null) {
				throw tpexFailure;
			}
			return tpexMonthlyByMonth.getOrDefault(month, tpexMonthly);
		}

		@Override
		public String tpexDailyQuotesJson() {
			if (tpexFailure != null) {
				throw tpexFailure;
			}
			return tpexDaily;
		}

		public final java.util.Map<java.time.LocalDate, String> tpexDailyByDate = new java.util.HashMap<>();
		public final java.util.List<java.time.LocalDate> tpexDailyRequests = new java.util.ArrayList<>();

		@Override
		public String tpexDailyQuotesJson(java.time.LocalDate date) {
			tpexDailyRequests.add(date);
			if (tpexFailure != null) {
				throw tpexFailure;
			}
			// 櫃買中心假日回空表（stat 還是 ok）
			return tpexDailyByDate.getOrDefault(date,
					"{\"tables\":[{\"data\":[]}],\"date\":\"" + date.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE) + "\",\"stat\":\"ok\"}");
		}

		@Override
		public String tpexDividendNoticesJson() {
			if (tpexFailure != null) {
				throw tpexFailure;
			}
			return tpexDividends;
		}

		// 分割與面額變更公告（DR-072）：預設都是合法的空表；splitFailure 只影響分割公告，不影響股價
		public static final String TWSE_SPLIT_EMPTY = "{\"stat\":\"OK\",\"data\":[]}";
		public static final String TPEX_SPLIT_EMPTY = "{\"tables\":[{\"data\":[]}],\"stat\":\"ok\"}";
		public String twseEtfSplitNotices = TWSE_SPLIT_EMPTY;
		public String twseEtfSplitResults = TWSE_SPLIT_EMPTY;
		public String twseParChangeNotices = TWSE_SPLIT_EMPTY;
		public String tpexEtfSplitNotices = TPEX_SPLIT_EMPTY;
		public String tpexEtfSplitResults = TPEX_SPLIT_EMPTY;
		public RuntimeException splitFailure;

		/** 分割公告回到預設（每個測試開始時呼叫）。 */
		public void resetSplits() {
			twseEtfSplitNotices = TWSE_SPLIT_EMPTY;
			twseEtfSplitResults = TWSE_SPLIT_EMPTY;
			twseParChangeNotices = TWSE_SPLIT_EMPTY;
			tpexEtfSplitNotices = TPEX_SPLIT_EMPTY;
			tpexEtfSplitResults = TPEX_SPLIT_EMPTY;
			splitFailure = null;
		}

		private String split(String json) {
			if (splitFailure != null) {
				throw splitFailure;
			}
			return json;
		}

		@Override
		public String twseEtfSplitNoticesJson() {
			return split(twseEtfSplitNotices);
		}

		@Override
		public String twseEtfSplitResultsJson(LocalDate from, LocalDate to) {
			return split(twseEtfSplitResults);
		}

		@Override
		public String twseParChangeNoticesJson(LocalDate from, LocalDate to) {
			return split(twseParChangeNotices);
		}

		@Override
		public String tpexEtfSplitNoticesJson() {
			return split(tpexEtfSplitNotices);
		}

		@Override
		public String tpexEtfSplitResultsJson(LocalDate from, LocalDate to) {
			return split(tpexEtfSplitResults);
		}

		// ---------- 報酬計算機的歷史參考價（DR-101）：預設都是合法的空表 ----------

		public String twseParResults = TWSE_SPLIT_EMPTY;
		public String twseReductionResults = TWSE_SPLIT_EMPTY;
		public String tpexReductionResults = TPEX_SPLIT_EMPTY;
		public RuntimeException twseReductionFailure;

		/** 報酬計算機的參考價表回到預設，請求紀錄也清掉（每個測試開始時呼叫）。 */
		public void resetAdjustments() {
			twseParResults = TWSE_SPLIT_EMPTY;
			twseReductionResults = TWSE_SPLIT_EMPTY;
			tpexReductionResults = TPEX_SPLIT_EMPTY;
			twseReductionFailure = null;
			resetSplits();
			resetSchedule();
		}

		@Override
		public String twseParChangeResultsJson(LocalDate from, LocalDate to) {
			scheduleCalls.add("twsePar " + from + "~" + to);
			return twseParResults;
		}

		@Override
		public String twseReductionResultsJson(LocalDate from, LocalDate to) {
			scheduleCalls.add("twseReduction " + from + "~" + to);
			if (twseReductionFailure != null) {
				throw twseReductionFailure;
			}
			return twseReductionResults;
		}

		@Override
		public String tpexReductionResultsJson(LocalDate from, LocalDate to) {
			scheduleCalls.add("tpexReduction " + from + "~" + to);
			return tpexReductionResults;
		}

		// ---------- 配息資料補齊（DR-093） ----------

		public static final String TWSE_HISTORY_EMPTY = "{\"stat\":\"OK\",\"fields\":[\"資料日期\",\"股票代號\",\"股票名稱\",\"權值+息值\",\"權/息\"],\"data\":[]}";
		public static final String TPEX_HISTORY_EMPTY = "{\"tables\":[]}";
		public static final String MOPS_EMPTY = "<table><tr><th>公司代號</th><th>公司名稱</th><th>股利所屬期間</th><th>權利分派基準日</th>"
				+ "<th>股票股利</th><th>現金股利</th></tr><tr><th>a</th><th>b</th><th>除權交易日</th><th>c</th><th>d</th><th>e</th>"
				+ "<th>除息交易日</th><th>現金股利發放日</th></tr></table>";
		public static final String ETF_EMPTY = "<table><tr><th>證券代號</th><th>證券簡稱</th><th>除息交易日</th><th>收益分配基準日</th>"
				+ "<th>收益分配發放日</th><th>收益分配金額 (每1受益權益單位)</th></tr></table>";

		public String twseHistory = TWSE_HISTORY_EMPTY;
		public String tpexHistory = TPEX_HISTORY_EMPTY;
		public String mopsSii = MOPS_EMPTY;
		public String mopsOtc = MOPS_EMPTY;
		public String twseEtf = ETF_EMPTY;
		public final java.util.Map<String, String> tpexEtf = new java.util.HashMap<>();
		public final java.util.List<String> scheduleCalls = new java.util.ArrayList<>();

		public void resetSchedule() {
			twseHistory = TWSE_HISTORY_EMPTY;
			tpexHistory = TPEX_HISTORY_EMPTY;
			mopsSii = MOPS_EMPTY;
			mopsOtc = MOPS_EMPTY;
			twseEtf = ETF_EMPTY;
			tpexEtf.clear();
			scheduleCalls.clear();
		}

		@Override
		public String twseDividendHistoryJson(LocalDate from, LocalDate to) {
			scheduleCalls.add("twseHistory " + from + "~" + to);
			return twseHistory;
		}

		@Override
		public String tpexDividendHistoryJson(LocalDate from, LocalDate to) {
			scheduleCalls.add("tpexHistory " + from + "~" + to);
			return tpexHistory;
		}

		@Override
		public String mopsPayDatesHtml(com.sideproject.stockledger.entity.StockMarket market, int rocYear) {
			scheduleCalls.add("mops " + market + " " + rocYear);
			return market == com.sideproject.stockledger.entity.StockMarket.TPEX ? mopsOtc : mopsSii;
		}

		@Override
		public String twseEtfPayDatesHtml(int year) {
			scheduleCalls.add("twseEtf " + year);
			return twseEtf;
		}

		@Override
		public String tpexEtfProductJson(String code) {
			scheduleCalls.add("tpexEtf " + code);
			return tpexEtf.getOrDefault(code, "{}");
		}

	}

}
