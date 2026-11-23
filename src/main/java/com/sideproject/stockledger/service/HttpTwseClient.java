package com.sideproject.stockledger.service;

import java.time.Duration;
import java.time.YearMonth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** 用 Spring 的 RestClient 連證交所與櫃買中心 OpenAPI（不新增套件）。逾時 30 秒。 */
@Component
public class HttpTwseClient implements TwseClient {

	private final RestClient client;
	private final RestClient siteClient;
	private final RestClient tpexClient;
	private final RestClient tpexSiteClient;

	public HttpTwseClient(@Value("${app.twse.base-url:https://openapi.twse.com.tw/v1}") String baseUrl,
			@Value("${app.twse.site-url:https://www.twse.com.tw}") String siteUrl,
			@Value("${app.tpex.base-url:https://www.tpex.org.tw/openapi/v1}") String tpexUrl,
			@Value("${app.tpex.site-url:https://www.tpex.org.tw}") String tpexSiteUrl) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(Duration.ofSeconds(30));
		factory.setReadTimeout(Duration.ofSeconds(30));
		this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
		this.siteClient = RestClient.builder().baseUrl(siteUrl).requestFactory(factory).build();
		this.tpexClient = RestClient.builder().baseUrl(tpexUrl).requestFactory(factory).build();
		this.tpexSiteClient = RestClient.builder().baseUrl(tpexSiteUrl).requestFactory(factory).build();
	}

	@Override
	public String monthlyQuotesJson(String code, YearMonth month) {
		String date = "%04d%02d01".formatted(month.getYear(), month.getMonthValue());
		return siteClient.get()
			.uri("/exchangeReport/STOCK_DAY?response=json&date={date}&stockNo={code}", date, code)
			.retrieve()
			.body(String.class);
	}

	/** 證交所網站「每日收盤行情」：不帶日期時回最新一個交易日，收盤後當天就有（DR-070）。 */
	@Override
	public String dailyQuotesJson() {
		return siteClient.get()
			.uri("/exchangeReport/MI_INDEX?response=json&type=ALLBUT0999")
			.retrieve()
			.body(String.class);
	}

	@Override
	public String dividendNoticesJson() {
		return get("/exchangeReport/TWT48U_ALL");
	}

	@Override
	public String tpexMonthlyQuotesJson(String code, YearMonth month) {
		String date = "%04d/%02d/01".formatted(month.getYear(), month.getMonthValue());
		return tpexSiteClient.get()
			.uri("/www/zh-tw/afterTrading/tradingStock?code={code}&date={date}&response=json", code, date)
			.retrieve()
			.body(String.class);
	}

	/** 櫃買中心網站「上櫃股票每日收盤行情」：不帶日期回今天，收盤後當天就有（DR-070）。 */
	@Override
	public String tpexDailyQuotesJson() {
		return tpexSiteClient.get().uri("/www/zh-tw/afterTrading/otc?type=EW&response=json").retrieve().body(String.class);
	}

	@Override
	public String tpexDividendNoticesJson() {
		return tpexClient.get().uri("/tpex_exright_prepost").retrieve().body(String.class);
	}

	private String get(String path) {
		return client.get().uri(path).retrieve().body(String.class);
	}

}
