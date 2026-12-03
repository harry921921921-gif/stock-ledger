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

		@Override
		public String monthlyQuotesJson(String code, YearMonth month) {
			monthlyCalls++;
			if (failure != null) {
				throw failure;
			}
			return monthly;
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

		@Override
		public String tpexMonthlyQuotesJson(String code, YearMonth month) {
			tpexMonthlyCalls++;
			if (tpexFailure != null) {
				throw tpexFailure;
			}
			return tpexMonthly;
		}

		@Override
		public String tpexDailyQuotesJson() {
			if (tpexFailure != null) {
				throw tpexFailure;
			}
			return tpexDaily;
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

	}

}
