package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.sideproject.stockledger.FakeTwseConfig;
import com.sideproject.stockledger.TestcontainersConfig;

/** 證交所資料寫入資料庫（spec 7.1）：新增或更新股票清單、收盤價不重複、除權息補上金額、每次留紀錄。 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ TestcontainersConfig.class, FakeTwseConfig.class })
class MarketDataServiceTest {

	@Autowired
	private MarketDataService service;

	@Autowired
	private FakeTwseConfig.FakeTwseClient twse;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private org.springframework.transaction.support.TransactionTemplate outer;

	@BeforeEach
	void setUp() {
		cleanSplits();
		jdbc.update("DELETE FROM cash_movement_revision");
		jdbc.update("DELETE FROM cash_movement");
		jdbc.update("DELETE FROM source_allocation");
		jdbc.update("DELETE FROM trade_revision");
		jdbc.update("DELETE FROM trade");
		jdbc.update("DELETE FROM pledge_collateral");
		jdbc.update("DELETE FROM stock_price");
		jdbc.update("DELETE FROM dividend");
		jdbc.update("DELETE FROM price_update_log");
		jdbc.update("DELETE FROM stock");
		twse.daily = TwseParserTest.DAILY;
		twse.dividends = TwseParserTest.DIVIDENDS;
		twse.failure = null;
		twse.tpexDaily = FakeTwseConfig.FakeTwseClient.TPEX_EMPTY;
		twse.tpexDividends = "[]";
		twse.tpexFailure = null;
		twse.tpexMonthly = "{}";
		twse.tpexMonthlyCalls = 0;
		twse.resetSplits();
	}

	/** 其他測試會 DELETE FROM stock，留下的分割公告會被外鍵擋住，所以用完就清。 */
	@AfterEach
	void cleanSplits() {
		jdbc.update("DELETE FROM auto_split_record");
		jdbc.update("DELETE FROM stock_split_announcement");
	}

	@Autowired
	private com.sideproject.stockledger.repository.StockSplitAnnouncementRepository splitRepository;

	@Autowired
	private com.sideproject.stockledger.repository.StockRepository stockRepository;

	@Autowired
	private com.sideproject.stockledger.repository.StockPriceRepository priceRepository;

	@Autowired
	private com.sideproject.stockledger.repository.DividendRepository dividendRepository;

	@Autowired
	private com.sideproject.stockledger.repository.PriceUpdateLogRepository logRepository;

	@Autowired
	private java.time.Clock clock;

	/** 排程只在週一到週五 14:10（DR-070）。 */
	@Test
	void scheduledOnlyWeekdaysAt1410() throws Exception {
		org.springframework.scheduling.annotation.Scheduled scheduled = MarketDataService.class.getMethod("scheduled")
			.getAnnotation(org.springframework.scheduling.annotation.Scheduled.class);

		assertThat(scheduled.cron()).isEqualTo("0 10 14 * * MON-FRI");
		assertThat(scheduled.zone()).isEqualTo("Asia/Taipei");
	}

	/** 15:00 補抓只在週一到週五（DR-071）。 */
	@Test
	void retryOnlyWeekdaysAt1500() throws Exception {
		org.springframework.scheduling.annotation.Scheduled scheduled = MarketDataService.class.getMethod("retry")
			.getAnnotation(org.springframework.scheduling.annotation.Scheduled.class);

		assertThat(scheduled.cron()).isEqualTo("0 0 15 * * MON-FRI");
		assertThat(scheduled.zone()).isEqualTo("Asia/Taipei");
	}

	/** 上市已經有今天的收盤價就不重抓；上櫃還沒有就補抓；除權息上次成功就不重抓（DR-071）。 */
	@Test
	void retrySkipsMarketThatAlreadyHasToday() {
		MarketDataService at1500 = serviceAt("2026-10-21T15:00:00+08:00");
		service.refreshPrices();
		service.refreshDividends();
		twse.tpexDaily = TwseParserTest.TPEX_DAILY.replace("20261119", "20261021");

		at1500.retryMissing();

		assertThat(logCount("PRICES")).isEqualTo(1);
		assertThat(logCount("DIVIDENDS")).isEqualTo(1);
		assertThat(logCount("TPEX_PRICES")).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_price p JOIN stock s ON s.id = p.stock_id "
				+ "WHERE s.code = '009815' AND p.trade_date = '2026-10-21'", Integer.class)).isEqualTo(1);
	}

	/** 14:10 抓失敗：15:00 上市收盤價與除權息都重抓（DR-071）。 */
	@Test
	void retryRefetchesAfterFailure() {
		MarketDataService at1500 = serviceAt("2026-10-21T15:00:00+08:00");
		twse.failure = new IllegalStateException("連不上");
		service.refreshPrices();
		service.refreshDividends();
		twse.failure = null;

		at1500.retryMissing();

		assertThat(logCount("PRICES")).isEqualTo(2);
		assertThat(logCount("DIVIDENDS")).isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_price p JOIN stock s ON s.id = p.stock_id "
				+ "WHERE s.code = '2330' AND p.trade_date = '2026-10-21'", Integer.class)).isEqualTo(1);
	}

	private MarketDataService serviceAt(String instant) {
		return new MarketDataService(twse, stockRepository, priceRepository, dividendRepository, logRepository, splitRepository, outer,
				java.time.Clock.fixed(java.time.OffsetDateTime.parse(instant).toInstant(),
						java.time.ZoneId.of("Asia/Taipei")),
				false);
	}

	private int logCount(String kind) {
		return jdbc.queryForObject("SELECT COUNT(*) FROM price_update_log WHERE kind = ?", Integer.class, kind);
	}

	/** 啟動時只在股票清單是空的（新安裝）才全部抓；已經有股票就不全部抓（DR-070）。 */
	@Test
	void startupFetchesOnlyWhenNoStocks() {
		// 固定在收盤行情那天 15:00：第二次啟動的背景補抓（DR-083）沒有要補的日子，不會在測試結束後還在查
		java.time.Clock at1500 = java.time.Clock.fixed(java.time.OffsetDateTime.parse("2026-10-21T15:00:00+08:00").toInstant(),
				java.time.ZoneId.of("Asia/Taipei"));
		MarketDataService enabled = new MarketDataService(twse, stockRepository, priceRepository, dividendRepository,
				logRepository, splitRepository, outer, at1500, true);

		enabled.onStartup();
		Integer logsAfterFirst = jdbc.queryForObject("SELECT COUNT(*) FROM price_update_log", Integer.class);
		// 收盤行情 3 檔＋除權息預告多 1 檔（00400A）
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock", Integer.class)).isEqualTo(4);
		assertThat(logsAfterFirst).isPositive();

		twse.daily = TwseParserTest.DAILY.replace("元大高股息", "元大台灣高股息");
		enabled.onStartup();

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_update_log", Integer.class)).isEqualTo(logsAfterFirst);
		assertThat(jdbc.queryForObject("SELECT name FROM stock WHERE code = '0056'", String.class)).isEqualTo("元大高股息");
	}

	/** 開機補抓（DR-083）：最近一個應該有收盤價的平日＝平日 14:10 以後是今天，否則是前一個平日。 */
	@Test
	void lastExpectedCloseDay() {
		assertThat(MarketDataService.lastExpectedCloseDay(java.time.LocalDateTime.parse("2026-10-27T14:10:00")))
			.isEqualTo(LocalDate.of(2026, 10, 27));
		assertThat(MarketDataService.lastExpectedCloseDay(java.time.LocalDateTime.parse("2026-10-27T14:09:59")))
			.isEqualTo(LocalDate.of(2026, 10, 26));
		// 週一早上 → 上週五；週六、週日 → 週五
		assertThat(MarketDataService.lastExpectedCloseDay(java.time.LocalDateTime.parse("2026-10-26T09:00:00")))
			.isEqualTo(LocalDate.of(2026, 10, 23));
		assertThat(MarketDataService.lastExpectedCloseDay(java.time.LocalDateTime.parse("2026-10-24T20:00:00")))
			.isEqualTo(LocalDate.of(2026, 10, 23));
		assertThat(MarketDataService.lastExpectedCloseDay(java.time.LocalDateTime.parse("2026-10-25T20:00:00")))
			.isEqualTo(LocalDate.of(2026, 10, 23));
	}

	/** 上市最新收盤 10/21（週三），10/27（週二）15:00 開機：補 22、23、26、27，跳過週末；26 是假日查不到就略過、不算失敗。 */
	@Test
	void backfillFillsMissingWeekdays() {
		service.refreshPrices();
		twse.dailyRequests.clear();
		twse.dailyByDate.clear();
		twse.dailyFailureOn.clear();
		for (String day : new String[] { "20261022", "20261023", "20261027" }) {
			twse.dailyByDate.put(LocalDate.parse(day, java.time.format.DateTimeFormatter.BASIC_ISO_DATE),
					TwseParserTest.DAILY.replace("20261021", day));
		}
		int logsBefore = logCount("PRICES");

		int days = serviceAt("2026-10-27T15:00:00+08:00").backfillMissing(java.time.Duration.ZERO);

		assertThat(twse.dailyRequests).containsExactly(LocalDate.of(2026, 10, 22), LocalDate.of(2026, 10, 23),
				LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 27));
		assertThat(days).isEqualTo(3);
		assertThat(jdbc.queryForList("SELECT DISTINCT p.trade_date FROM stock_price p JOIN stock s ON s.id = p.stock_id "
				+ "WHERE s.code = '0056' ORDER BY p.trade_date", LocalDate.class))
			.containsExactly(LocalDate.of(2026, 10, 21), LocalDate.of(2026, 10, 22), LocalDate.of(2026, 10, 23),
					LocalDate.of(2026, 10, 27));
		assertThat(logCount("PRICES")).isEqualTo(logsBefore + 3);
		// 上櫃一筆收盤價都沒有：不補（新安裝由「股票清單是空的」那條抓）
		assertThat(twse.tpexDailyRequests).isEmpty();
	}

	/** 已經有最近一個應該有的收盤價：不查。 */
	@Test
	void backfillSkipsWhenUpToDate() {
		service.refreshPrices();
		twse.dailyRequests.clear();

		assertThat(serviceAt("2026-10-21T20:00:00+08:00").backfillMissing(java.time.Duration.ZERO)).isZero();
		assertThat(serviceAt("2026-10-22T09:00:00+08:00").backfillMissing(java.time.Duration.ZERO)).isZero();
		assertThat(twse.dailyRequests).isEmpty();
	}

	/** 網路錯誤：記一筆失敗紀錄，這一邊不再往下查（不重試，等下次啟動或排程）；另一邊照補。 */
	@Test
	void backfillStopsMarketOnError() {
		service.refreshPrices();
		twse.tpexDaily = TwseParserTest.TPEX_DAILY;
		service.refreshTpexPrices();
		twse.dailyRequests.clear();
		twse.dailyByDate.clear();
		twse.dailyFailureOn.clear();
		twse.tpexDailyRequests.clear();
		// 往回 31 天是 10/23（週五），10/22 不查
		twse.dailyFailureOn.put(LocalDate.of(2026, 10, 23), new IllegalStateException("連不上"));
		int failedBefore = jdbc.queryForObject("SELECT COUNT(*) FROM price_update_log WHERE kind = 'PRICES' AND result <> '成功'",
				Integer.class);

		serviceAt("2026-11-23T15:00:00+08:00").backfillMissing(java.time.Duration.ZERO);

		assertThat(twse.dailyRequests).containsExactly(LocalDate.of(2026, 10, 23));
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_update_log WHERE kind = 'PRICES' AND result <> '成功'",
				Integer.class)).isEqualTo(failedBefore + 1);
		// 上櫃最新 11/19（週四）→ 補 11/20、11/23
		assertThat(twse.tpexDailyRequests).containsExactly(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 23));
	}

	/** 最多往回 31 天：最新收盤 10/21、12/15 開機，從 11/14 起補（週六，所以第一個查的是 11/16）。 */
	@Test
	void backfillAtMost31Days() {
		service.refreshPrices();
		twse.dailyRequests.clear();
		twse.dailyByDate.clear();
		twse.dailyFailureOn.clear();

		serviceAt("2026-12-15T15:00:00+08:00").backfillMissing(java.time.Duration.ZERO);

		assertThat(twse.dailyRequests.get(0)).isEqualTo(LocalDate.of(2026, 11, 16));
		assertThat(twse.dailyRequests.get(twse.dailyRequests.size() - 1)).isEqualTo(LocalDate.of(2026, 12, 15));
		assertThat(twse.dailyRequests).hasSize(22);
	}


	@Test
	void refreshPricesCreatesStocksAndPrices() {
		int written = service.refreshPrices();

		assertThat(written).isEqualTo(2);
		assertThat(jdbc.queryForList("SELECT code, kind FROM stock ORDER BY code"))
			.extracting(r -> r.get("code") + ":" + r.get("kind"))
			.containsExactly("0056:ETF", "2330:STOCK", "9999:STOCK");
		assertThat(jdbc.queryForObject("SELECT close_price FROM stock_price p JOIN stock s ON s.id = p.stock_id "
				+ "WHERE s.code = '2330'", java.math.BigDecimal.class)).isEqualByComparingTo("2420");
		assertThat(service.latestPriceDate()).contains(LocalDate.of(2026, 10, 21));
		assertThat(jdbc.queryForMap("SELECT kind, row_count, result, data_date FROM price_update_log"))
			.containsEntry("kind", "PRICES")
			.containsEntry("row_count", 2)
			.containsEntry("result", "成功");
	}

	@Test
	void closeOnUsesStoredPrice() {
		service.refreshPrices();
		twse.monthlyCalls = 0;

		assertThat(service.closeOn("2330", LocalDate.of(2026, 10, 21))).hasValueSatisfying(
				v -> assertThat(v).isEqualByComparingTo("2420"));
		assertThat(twse.monthlyCalls).isZero();
	}

	@Test
	void closeOnFetchesMonthAndStores() {
		service.refreshPrices();
		twse.monthly = TwseParserTest.MONTHLY;

		assertThat(service.closeOn("0056", LocalDate.of(2026, 7, 28))).hasValueSatisfying(
				v -> assertThat(v).isEqualByComparingTo("75.15"));
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_price p JOIN stock s ON s.id = p.stock_id "
				+ "WHERE s.code = '0056' AND p.trade_date BETWEEN '2026-07-01' AND '2026-07-31'", Integer.class)).isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_update_log WHERE kind = 'HISTORY' "
				+ "AND result = '成功'", Integer.class)).isEqualTo(1);
	}

	@Test
	void closeOnHolidayIsEmpty() {
		service.refreshPrices();
		twse.monthly = TwseParserTest.MONTHLY;

		assertThat(service.closeOn("0056", LocalDate.of(2026, 7, 26))).isEmpty();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_price WHERE trade_date = '2026-07-26'",
				Integer.class)).isZero();
	}

	@Test
	void closeOnUnknownStockIsEmptyWithoutFetch() {
		assertThat(service.closeOn("1234", LocalDate.of(2026, 7, 28))).isEmpty();
		assertThat(twse.monthlyCalls).isZero();
	}

	@Test
	void closeOnNetworkErrorIsEmptyAndLogged() {
		service.refreshPrices();
		twse.failure = new IllegalStateException("連不上");

		assertThat(service.closeOn("0056", LocalDate.of(2026, 7, 28))).isEmpty();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_update_log WHERE kind = 'HISTORY' "
				+ "AND result LIKE '失敗%'", Integer.class)).isEqualTo(1);
	}

	/** 價格超出欄位範圍：存不進去，但抓到的價格仍回傳，失敗紀錄要留下來。 */
	@Test
	void closeOnSaveFailureStillReturnsPriceAndLogsFailure() {
		service.refreshPrices();
		twse.monthly = TwseParserTest.MONTHLY.replace("\"75.15\",\"-1.05\"", "\"999,999,999.00\",\"-1.05\"");

		assertThat(service.closeOn("0056", LocalDate.of(2026, 7, 28))).hasValueSatisfying(
				v -> assertThat(v).isEqualByComparingTo("999999999"));
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_price WHERE trade_date = '2026-07-28'",
				Integer.class)).isZero();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_update_log WHERE kind = 'HISTORY' "
				+ "AND result LIKE '失敗%'", Integer.class)).isEqualTo(1);
	}

	/** 在呼叫端的交易裡呼叫：不管成功或失敗，呼叫端自己的寫入都還能 commit。 */
	@Test
	void closeOnInsideOuterTransactionDoesNotBreakIt() {
		service.refreshPrices();
		twse.monthly = TwseParserTest.MONTHLY.replace("\"75.15\",\"-1.05\"", "\"999,999,999.00\",\"-1.05\"");

		outer.executeWithoutResult(status -> {
			assertThat(service.closeOn("0056", LocalDate.of(2026, 7, 28))).isPresent();
			twse.monthly = TwseParserTest.MONTHLY;
			assertThat(service.closeOn("0056", LocalDate.of(2026, 7, 27))).isPresent();
			jdbc.update("INSERT INTO price_update_log (run_at, kind, row_count, result) "
					+ "VALUES (NOW(), 'PRICES', 0, '外層寫入')");
		});

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_update_log WHERE result = '外層寫入'",
				Integer.class)).isEqualTo(1);
	}

	/** 同一天再抓一次不重複寫入；名稱改了就更新。 */
	@Test
	void refreshTwiceDoesNotDuplicate() {
		service.refreshPrices();
		twse.daily = TwseParserTest.DAILY.replace("元大高股息", "元大台灣高股息");

		assertThat(service.refreshPrices()).isZero();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_price", Integer.class)).isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT name FROM stock WHERE code = '0056'", String.class))
			.isEqualTo("元大台灣高股息");
	}

	/** 抓不到（網路、格式錯）只記紀錄，不丟例外。 */
	@Test
	void failureIsLogged() {
		twse.failure = new IllegalStateException("連不上");

		assertThat(service.refreshPrices()).isZero();
		assertThat(jdbc.queryForObject("SELECT result FROM price_update_log", String.class)).startsWith("失敗");

		twse.failure = null;
		twse.daily = "<html>302</html>";
		service.refreshPrices();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_update_log WHERE result LIKE '失敗%'", Integer.class))
			.isEqualTo(2);
	}

	/** 除權息：新增；之後公告了金額就補上（空白不蓋掉已有的值）。 */
	@Test
	void dividendsUpsert() {
		service.refreshPrices();
		service.refreshDividends();
		assertThat(jdbc.queryForObject("SELECT cash_per_share FROM dividend d JOIN stock s ON s.id = d.stock_id "
				+ "WHERE s.code = '0056'", java.math.BigDecimal.class)).isEqualByComparingTo("1.72");
		assertThat(jdbc.queryForObject("SELECT cash_per_share FROM dividend d JOIN stock s ON s.id = d.stock_id "
				+ "WHERE s.code = '00400A'", java.math.BigDecimal.class)).isNull();

		twse.dividends = TwseParserTest.DIVIDENDS.replace("\"CashDividend\":\"\"", "\"CashDividend\":\"0.25\"")
			.replace("\"CashDividend\":\"1.720000\"", "\"CashDividend\":\"\"");
		service.refreshDividends();

		assertThat(jdbc.queryForObject("SELECT cash_per_share FROM dividend d JOIN stock s ON s.id = d.stock_id "
				+ "WHERE s.code = '00400A'", java.math.BigDecimal.class)).isEqualByComparingTo("0.25");
		assertThat(jdbc.queryForObject("SELECT cash_per_share FROM dividend d JOIN stock s ON s.id = d.stock_id "
				+ "WHERE s.code = '0056'", java.math.BigDecimal.class)).isEqualByComparingTo("1.72");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dividend", Integer.class)).isEqualTo(2);
	}

	// ---------- 上櫃（DR-049） ----------

	/** 櫃買中心收盤價：新股票記成上櫃（TPEX）、寫收盤價、另外一筆 TPEX_PRICES 紀錄；沒成交的不寫價格。 */
	@Test
	void refreshTpexPricesCreatesOtcStocks() {
		twse.tpexDaily = TwseParserTest.TPEX_DAILY;

		int written = service.refreshTpexPrices();

		assertThat(written).isEqualTo(3);
		assertThat(jdbc.queryForList("SELECT CONCAT(code, ':', kind, ':', market) FROM stock ORDER BY code", String.class))
			.containsExactly("00411A:ETF:TPEX", "009815:ETF:TPEX", "6488:STOCK:TPEX", "6547:STOCK:TPEX");
		assertThat(jdbc.queryForObject("SELECT close_price FROM stock_price p JOIN stock s ON s.id = p.stock_id "
				+ "WHERE s.code = '009815'", java.math.BigDecimal.class)).isEqualByComparingTo("11.02");
		assertThat(jdbc.queryForMap("SELECT kind, row_count, result FROM price_update_log"))
			.containsEntry("kind", "TPEX_PRICES")
			.containsEntry("row_count", 3)
			.containsEntry("result", "成功");
	}

	/** 上市清單已經有的代號（理論上不會重複）：不改市場、不覆蓋名稱，照樣寫收盤價。 */
	@Test
	void tpexDoesNotTakeOverTwseCode() {
		service.refreshPrices();
		twse.tpexDaily = """
				{"tables":[{"title":"上櫃股票每日收盤行情","data":[["0056","假的","40.00"]]}],"date":"20261021","stat":"ok"}
				""";

		service.refreshTpexPrices();

		assertThat(jdbc.queryForObject("SELECT CONCAT(name, ':', market) FROM stock WHERE code = '0056'", String.class))
			.isEqualTo("元大高股息:TWSE");
	}

	/** 「股價更新至」：上市、上櫃日期不同時顯示比較舊的那一天（spec 7.1-6）；只有一邊有資料就用那一邊。 */
	@Test
	void latestPriceDateIsOlderOfTwoMarkets() {
		service.refreshPrices(); // 上市 2026-10-21
		assertThat(service.latestPriceDate()).contains(LocalDate.of(2026, 10, 21));

		twse.tpexDaily = TwseParserTest.TPEX_DAILY.replace("20261119", "20261020");
		service.refreshTpexPrices();

		assertThat(service.latestPriceDate()).contains(LocalDate.of(2026, 10, 20));
	}

	/** 櫃買除權息：和上市同一張表；抓不到只記 TPEX_DIVIDENDS 失敗紀錄，不影響上市。 */
	@Test
	void tpexDividendsAndFailureIsolated() {
		twse.tpexDaily = TwseParserTest.TPEX_DAILY;
		service.refreshTpexPrices();
		twse.tpexDividends = TwseParserTest.TPEX_DIVIDENDS;

		assertThat(service.refreshTpexDividends()).isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dividend d JOIN stock s ON s.id = d.stock_id "
				+ "WHERE s.code = '009815'", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT market FROM stock WHERE code = '3680'", String.class)).isEqualTo("TPEX");

		twse.tpexFailure = new IllegalStateException("櫃買連不上");
		assertThat(service.refreshTpexPrices()).isZero();
		assertThat(service.refreshPrices()).isEqualTo(2);
		assertThat(jdbc.queryForList("SELECT CONCAT(kind, ':', LEFT(result, 2)) FROM price_update_log ORDER BY id",
				String.class)).endsWith("TPEX_PRICES:失敗", "PRICES:成功");
	}

	/** 上櫃股票的歷史收盤價向櫃買中心「個股日成交資訊」抓（格式照 2026-11-19 實際回應），不問證交所。 */
	@Test
	void closeOnOtcUsesTpexHistory() {
		twse.tpexDaily = TwseParserTest.TPEX_DAILY;
		service.refreshTpexPrices();
		twse.monthlyCalls = 0;
		twse.tpexMonthly = """
				{"tables":[{"title":"個股日成交資訊","data":[["115/10/01","3,156","38,125","11.97","12.15","11.97","12.15","0.22","1,035"],["115/10/02","1,296","15,637","12.15","12.15","12.03","12.07","-0.08","632"]],"totalCount":2}],"stat":"ok"}
				""";

		assertThat(service.closeOn("009815", LocalDate.of(2026, 10, 2))).hasValueSatisfying(
				v -> assertThat(v).isEqualByComparingTo("12.07"));
		assertThat(twse.tpexMonthlyCalls).isEqualTo(1);
		assertThat(twse.monthlyCalls).isZero();
		assertThat(service.closeOn("009815", LocalDate.of(2026, 10, 1))).hasValueSatisfying(
				v -> assertThat(v).isEqualByComparingTo("12.15"));
		assertThat(twse.tpexMonthlyCalls).isEqualTo(1);
	}

	// ---------- 分割與面額變更公告（DR-072） ----------

	private void addStock(String code) {
		jdbc.update("INSERT INTO stock (code, name, kind, market, updated_at) VALUES (?, ?, 'ETF', 'TWSE', NOW())", code,
				code);
	}

	private java.util.Map<String, Object> announcement(String code) {
		return jdbc.queryForMap("SELECT a.* FROM stock_split_announcement a JOIN stock s ON s.id = a.stock_id "
				+ "WHERE s.code = ?", code);
	}

	/** 先只有參考價表（比例用算的），之後拿到預告表：還是一筆，比例改成公告上的。 */
	@Test
	void previewRatioWinsOverComputed() {
		addStock("00662");
		twse.twseEtfSplitResults = TwseSplitParserTest.TWSE_ETF_RESULTS;
		assertThat(service.refreshSplits()).isEqualTo(1);
		assertThat(announcement("00662")).containsEntry("ratio_from_prices", true);

		twse.twseEtfSplitNotices = TwseSplitParserTest.TWSE_ETF_NOTICES.replace("0053", "00662")
			.replace("115/12/02", "115/11/11")
			.replace("115/12/08", "115/11/17")
			.replace("8.00000000", "5.00000000");
		service.refreshSplits();

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_split_announcement", Integer.class)).isEqualTo(1);
		var row = announcement("00662");
		assertThat(row).containsEntry("ratio_from_prices", false).containsEntry("halt_date",
				java.sql.Date.valueOf("2026-11-11"));
		assertThat((java.math.BigDecimal) row.get("ratio")).isEqualByComparingTo("5");
	}

	/** 代號不在股票清單（還沒抓到的新商品）就略過那一筆，其他照存，紀錄是成功。 */
	@Test
	void unknownCodeSkipped() {
		addStock("0053");
		twse.twseEtfSplitNotices = TwseSplitParserTest.TWSE_ETF_NOTICES;
		twse.twseParChangeNotices = TwseSplitParserTest.TWSE_PAR_NOTICES;

		assertThat(service.refreshSplits()).isEqualTo(1);

		assertThat(announcement("0053")).containsEntry("kind", "SPLIT").containsEntry("source", "TWSE_ETF");
		assertThat(jdbc.queryForObject("SELECT result FROM price_update_log WHERE kind = 'SPLITS'", String.class))
			.isEqualTo(MarketDataService.OK);
	}

	/** 抓分割公告失敗只記一筆失敗紀錄，股價照常寫入；15:00 補抓會重抓。 */
	@Test
	void splitFetchFailureLogged() {
		MarketDataService at1500 = serviceAt("2026-10-21T15:00:00+08:00");
		twse.splitFailure = new IllegalStateException("連不上");

		service.refreshPrices();
		service.refreshSplits();
		service.refreshTpexSplits();

		assertThat(jdbc.queryForObject("SELECT result FROM price_update_log WHERE kind = 'SPLITS'", String.class))
			.startsWith("失敗");
		assertThat(logCount("TPEX_SPLITS")).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_price", Integer.class)).isPositive();

		twse.splitFailure = null;
		at1500.retryMissing();
		assertThat(logCount("SPLITS")).isEqualTo(2);
		assertThat(logCount("TPEX_SPLITS")).isEqualTo(2);
	}

}
