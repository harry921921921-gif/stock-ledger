package com.sideproject.stockledger;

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

		public String daily = "[]";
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
		public String tpexDaily = "[]";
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

	}

}
