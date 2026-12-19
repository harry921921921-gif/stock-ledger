package com.sideproject.stockledger.service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.sideproject.stockledger.entity.StockMarket;

/** 用 Spring 的 RestClient 連證交所與櫃買中心 OpenAPI（不新增套件）。逾時 30 秒。 */
@Component
public class HttpTwseClient implements TwseClient {

	private final RestClient client;
	private final RestClient siteClient;
	private final RestClient tpexClient;
	private final RestClient tpexSiteClient;
	private final RestClient mopsClient;
	private final RestClient tpexInfoClient;

	public HttpTwseClient(@Value("${app.twse.base-url:https://openapi.twse.com.tw/v1}") String baseUrl,
			@Value("${app.twse.site-url:https://www.twse.com.tw}") String siteUrl,
			@Value("${app.tpex.base-url:https://www.tpex.org.tw/openapi/v1}") String tpexUrl,
			@Value("${app.tpex.site-url:https://www.tpex.org.tw}") String tpexSiteUrl,
			@Value("${app.mops.url:https://mopsov.twse.com.tw}") String mopsUrl,
			@Value("${app.tpex.info-url:https://info.tpex.org.tw}") String tpexInfoUrl) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(Duration.ofSeconds(30));
		// 證交所除權息表一次查一年要十幾秒，尖峰時更久（spec 7.1-8）
		factory.setReadTimeout(Duration.ofSeconds(60));
		this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
		this.siteClient = RestClient.builder().baseUrl(siteUrl).requestFactory(factory).build();
		this.tpexClient = RestClient.builder().baseUrl(tpexUrl).requestFactory(factory).build();
		this.tpexSiteClient = RestClient.builder().baseUrl(tpexSiteUrl).requestFactory(factory).build();
		this.mopsClient = RestClient.builder().baseUrl(mopsUrl).requestFactory(factory).build();
		this.tpexInfoClient = RestClient.builder().baseUrl(tpexInfoUrl).requestFactory(factory).build();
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

	/** 證交所「每日收盤行情」帶日期（DR-083 開機補抓）：date=YYYYMMDD（2026-12-15 實測）。 */
	@Override
	public String dailyQuotesJson(LocalDate date) {
		return siteClient.get()
			.uri("/exchangeReport/MI_INDEX?response=json&date={date}&type=ALLBUT0999", date.format(DateTimeFormatter.BASIC_ISO_DATE))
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

	/**
	 * 櫃買中心「上櫃股票每日收盤行情」帶日期（DR-083）：date=YYYY/MM/DD（2026-12-15 實測；YYYYMMDD 會被忽略、回今天，
	 * 所以收盤價一律照回傳資料上的日期存）。
	 */
	@Override
	public String tpexDailyQuotesJson(LocalDate date) {
		String day = "%04d/%02d/%02d".formatted(date.getYear(), date.getMonthValue(), date.getDayOfMonth());
		return tpexSiteClient.get()
			.uri("/www/zh-tw/afterTrading/otc?type=EW&response=json&date={date}", day)
			.retrieve()
			.body(String.class);
	}

	@Override
	public String tpexDividendNoticesJson() {
		return tpexClient.get().uri("/tpex_exright_prepost").retrieve().body(String.class);
	}

	@Override
	public String twseEtfSplitNoticesJson() {
		return siteClient.get().uri("/rwd/zh/split/TWTC9U?response=json").retrieve().body(String.class);
	}

	@Override
	public String twseEtfSplitResultsJson(LocalDate from, LocalDate to) {
		return siteClient.get()
			.uri("/rwd/zh/split/TWTCAU?startDate={from}&endDate={to}&response=json", basic(from), basic(to))
			.retrieve()
			.body(String.class);
	}

	@Override
	public String twseParChangeNoticesJson(LocalDate from, LocalDate to) {
		return siteClient.get()
			.uri("/rwd/zh/change/TWTB7U?startDate={from}&endDate={to}&response=json", basic(from), basic(to))
			.retrieve()
			.body(String.class);
	}

	/** 櫃買中心網站報表用 POST 表單（和網頁上的查詢一樣）；日期是 yyyy/MM/dd，2026-11-25 實測。 */
	@Override
	public String tpexEtfSplitNoticesJson() {
		return tpexSiteClient.post()
			.uri("/www/zh-tw/bulletin/etfSplit")
			.contentType(MediaType.APPLICATION_FORM_URLENCODED)
			.body("response=json")
			.retrieve()
			.body(String.class);
	}

	@Override
	public String tpexEtfSplitResultsJson(LocalDate from, LocalDate to) {
		return tpexSiteClient.post()
			.uri("/www/zh-tw/bulletin/etfSplitRslt")
			.contentType(MediaType.APPLICATION_FORM_URLENCODED)
			.body("startDate=" + slash(from) + "&endDate=" + slash(to) + "&response=json")
			.retrieve()
			.body(String.class);
	}


	// ---------- 配息資料補齊（DR-093，2026-12-17 實測） ----------

	@Override
	public String twseDividendHistoryJson(LocalDate from, LocalDate to) {
		return siteClient.get()
			.uri("/rwd/zh/exRight/TWT49U?startDate={from}&endDate={to}&response=json", basic(from), basic(to))
			.retrieve()
			.body(String.class);
	}

	@Override
	public String tpexDividendHistoryJson(LocalDate from, LocalDate to) {
		return tpexSiteClient.post()
			.uri("/www/zh-tw/bulletin/exDailyQ")
			.contentType(MediaType.APPLICATION_FORM_URLENCODED)
			.body("startDate=" + slash(from) + "&endDate=" + slash(to) + "&response=json")
			.retrieve()
			.body(String.class);
	}

	// ---------- 報酬計算機的歷史參考價（DR-101，2026-12-18 實測） ----------

	@Override
	public String twseParChangeResultsJson(LocalDate from, LocalDate to) {
		return siteClient.get()
			.uri("/rwd/zh/change/TWTB8U?startDate={from}&endDate={to}&response=json", basic(from), basic(to))
			.retrieve()
			.body(String.class);
	}

	@Override
	public String twseReductionResultsJson(LocalDate from, LocalDate to) {
		return siteClient.get()
			.uri("/rwd/zh/reducation/TWTAUU?startDate={from}&endDate={to}&response=json", basic(from), basic(to))
			.retrieve()
			.body(String.class);
	}

	@Override
	public String tpexReductionResultsJson(LocalDate from, LocalDate to) {
		return tpexSiteClient.post()
			.uri("/www/zh-tw/bulletin/revivt")
			.contentType(MediaType.APPLICATION_FORM_URLENCODED)
			.body("startDate=" + slash(from) + "&endDate=" + slash(to) + "&response=json")
			.retrieve()
			.body(String.class);
	}

	/** 舊版公開資訊觀測站（mopsov）；TYPEK：sii 上市、otc 上櫃。 */
	@Override
	public String mopsPayDatesHtml(StockMarket market, int rocYear) {
		String typek = market == StockMarket.TPEX ? "otc" : "sii";
		return mopsClient.post()
			.uri("/mops/web/ajax_t108sb27")
			.contentType(MediaType.APPLICATION_FORM_URLENCODED)
			.body("encodeURIComponent=1&step=1&firstin=1&off=1&TYPEK=" + typek + "&year=" + rocYear)
			.retrieve()
			.body(String.class);
	}

	@Override
	public String twseEtfPayDatesHtml(int year) {
		return siteClient.get()
			.uri("/zh/ETFortune/dividendList?stkNo=&startDate={year}&endDate={year}", year, year)
			.retrieve()
			.body(String.class);
	}

	@Override
	public String tpexEtfProductJson(String code) {
		return tpexInfoClient.get()
			.uri("/api/etfProduct?lang=zh-tw&query={code}", code)
			.retrieve()
			.body(String.class);
	}
	private static String basic(LocalDate date) {
		return date.format(DateTimeFormatter.BASIC_ISO_DATE);
	}

	private static String slash(LocalDate date) {
		return date.format(DateTimeFormatter.ofPattern("yyyy/MM/dd"));
	}

	private String get(String path) {
		return client.get().uri(path).retrieve().body(String.class);
	}

}
