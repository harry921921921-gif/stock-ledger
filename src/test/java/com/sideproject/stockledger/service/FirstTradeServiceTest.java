package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Optional;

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
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockMarket;
import com.sideproject.stockledger.repository.StockRepository;

/** 報酬計算機的起點：資料起點以後第一個有成交的日子（spec 5.7-2，DR-102）。 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ TestcontainersConfig.class, FakeTwseConfig.class })
class FirstTradeServiceTest {

	@Autowired
	private FirstTradeService service;

	@Autowired
	private FakeTwseConfig.FakeTwseClient twse;

	@Autowired
	private StockRepository stocks;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private Clock clock;

	/** 證交所 STOCK_DAY 的格式：一個月只放一天。 */
	static String month(YearMonth m, int day, String close) {
		String date = "%d/%02d/%02d".formatted(m.getYear() - 1911, m.getMonthValue(), day);
		return """
				{"stat":"OK","fields":["日期","成交股數","成交金額","開盤價","最高價","最低價","收盤價","漲跌價差","成交筆數","註記"],
				"data":[["%s","1,000","10,000","%s","%s","%s","%s","+0.00","10",""]]}
				""".formatted(date, close, close, close, close);
	}

	/** from 到這個月每個月都有成交（每月 day 號）。 */
	private void tradedFrom(YearMonth from, int day, String close) {
		for (YearMonth m = from; !m.isAfter(YearMonth.now(clock)); m = m.plusMonths(1)) {
			twse.monthlyByMonth.put(m, month(m, day, close));
		}
	}

	@BeforeEach
	void setUp() {
		clean();
		twse.monthly = "{}";
		twse.failure = null;
		twse.monthlyByMonth.clear();
		twse.monthlyRequests.clear();
		stocks.save(Stock.create("2330", "台積電", StockMarket.TWSE, LocalDateTime.now(clock)));
	}

	@AfterEach
	void clean() {
		for (String table : new String[] { "price_adjustment_event", "cash_movement_revision", "cash_movement",
				"source_allocation", "trade_revision", "trade", "pledge_collateral", "auto_split_record",
				"stock_split_announcement", "stock_price", "dividend", "price_update_log", "stock" }) {
			jdbc.update("DELETE FROM " + table);
		}
		twse.monthlyByMonth.clear();
		twse.monthlyByMonth.clear();
		twse.tpexMonthlyByMonth.clear();
		twse.monthlyCalls = 0;
		twse.tpexMonthlyCalls = 0;
		twse.dailyByDate.clear();
		twse.dailyRequests.clear();
	}

	private LocalDate firstTradeDate() {
		return stocks.findByCode("2330").orElseThrow().getFirstTradeDate();
	}

	@Test
	void firstClose_listedBeforeFloor() {
		twse.monthlyByMonth.put(YearMonth.of(2011, 1), month(YearMonth.of(2011, 1), 3, "100.00"));

		Optional<TwseParser.DailyQuote> first = service.firstCloseOnOrAfter("2330", LocalDate.of(2011, 1, 1));

		assertThat(first).get().extracting(TwseParser.DailyQuote::date).isEqualTo(LocalDate.of(2011, 1, 3));
		assertThat(first.get().close()).isEqualByComparingTo("100.00");
		assertThat(firstTradeDate()).isNull();
		assertThat(twse.monthlyRequests).hasSize(1);
	}

	@Test
	void firstClose_listedAfterFloor() {
		tradedFrom(YearMonth.of(2023, 7), 12, "15.00");

		Optional<TwseParser.DailyQuote> first = service.firstCloseOnOrAfter("2330", LocalDate.of(2011, 1, 1));

		assertThat(first).get().extracting(TwseParser.DailyQuote::date).isEqualTo(LocalDate.of(2023, 7, 12));
		assertThat(firstTradeDate()).isEqualTo(LocalDate.of(2023, 7, 12));

		twse.monthlyRequests.clear();
		Optional<TwseParser.DailyQuote> again = service.firstCloseOnOrAfter("2330", LocalDate.of(2011, 1, 1));

		assertThat(again).get().extracting(TwseParser.DailyQuote::date).isEqualTo(LocalDate.of(2023, 7, 12));
		assertThat(twse.monthlyRequests).isEmpty();
	}

	/** 2020-04～06 停牌：二分法可能停在 2020-07，往前查要找回 2020-03。 */
	@Test
	void firstTradeMonth_skipsSuspension() {
		twse.monthlyByMonth.put(YearMonth.of(2020, 3), month(YearMonth.of(2020, 3), 2, "50.00"));
		tradedFrom(YearMonth.of(2020, 7), 1, "60.00");

		Optional<TwseParser.DailyQuote> first = service.firstCloseOnOrAfter("2330", LocalDate.of(2019, 1, 1));

		assertThat(first).get().extracting(TwseParser.DailyQuote::date).isEqualTo(LocalDate.of(2020, 3, 2));
		assertThat(firstTradeDate()).isEqualTo(LocalDate.of(2020, 3, 2));
	}

	@Test
	void firstClose_noDataAtAll() {
		assertThat(service.firstCloseOnOrAfter("2330", LocalDate.of(2011, 1, 1))).isEmpty();
		assertThat(firstTradeDate()).isNull();
	}

	// ---------- 上市 ETF 起點補到 2004-02-11（DR-104）：2010 年以前用每日收盤行情一天一天找 ----------

	private static final LocalDate MI_START = FirstTradeService.MI_INDEX_START;

	private static final LocalDate STOCK_DAY_START = FirstTradeService.STOCK_DAY_START;

	/** 證交所每日收盤行情（MI_INDEX）的格式：rows 是「代號 收盤」。 */
	static String miIndex(LocalDate date, String... rows) {
		StringBuilder data = new StringBuilder();
		for (String row : rows) {
			String[] p = row.split(" ");
			if (data.length() > 0) {
				data.append(',');
			}
			data.append("[\"%s\",\"名稱\",\"1,000\",\"10\",\"10,000\",\"%s\",\"%s\",\"%s\",\"%s\",\"\",\"0.00\",\"\",\"\",\"\",\"\",\"0.00\"]"
				.formatted(p[0], p[1], p[1], p[1], p[1]));
		}
		return "{\"stat\":\"OK\",\"date\":\"%s\",\"tables\":[{\"title\":\"每日收盤行情(全部(不含權證、牛熊證))\",\"data\":[%s]}]}"
			.formatted(date.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE), data);
	}

	/** 2004-02-11～2009-12-31 每個平日都開市：0050 一直有，0056 從 listed 起才有。 */
	private void earlyDays(LocalDate listed) {
		for (LocalDate d = MI_START; d.isBefore(STOCK_DAY_START); d = d.plusDays(1)) {
			if (d.getDayOfWeek().getValue() >= 6) {
				continue;
			}
			twse.dailyByDate.put(d, d.isBefore(listed) ? miIndex(d, "0050 50.00") : miIndex(d, "0050 50.00", "0056 25.00"));
		}
	}

	private LocalDate firstTradeDateOf(String code) {
		return stocks.findByCode(code).orElseThrow().getFirstTradeDate();
	}

	/** 2003 年上市的 0050：2004-02-11 就有成交 → 從 2004-02-11 起算，收盤價存起來，不記 first_trade_date。 */
	@Test
	void firstClose_etfListedBefore2004_usesMiIndexStart() {
		stocks.save(Stock.create("0050", "元大台灣50", StockMarket.TWSE, LocalDateTime.now(clock)));
		twse.monthlyByMonth.put(YearMonth.of(2010, 1), month(YearMonth.of(2010, 1), 4, "55.00"));
		twse.dailyByDate.put(MI_START, miIndex(MI_START, "0050 48.37"));

		Optional<TwseParser.DailyQuote> first = service.firstCloseOnOrAfter("0050", MI_START);

		assertThat(first).get().extracting(TwseParser.DailyQuote::date).isEqualTo(MI_START);
		assertThat(first.get().close()).isEqualByComparingTo("48.37");
		assertThat(firstTradeDateOf("0050")).isNull();
		assertThat(jdbc.queryForObject("SELECT close_price FROM stock_price p JOIN stock s ON s.id = p.stock_id "
				+ "WHERE s.code = '0050' AND p.trade_date = ?", java.math.BigDecimal.class, MI_START))
			.isEqualByComparingTo("48.37");
	}

	/** 2007-12-26 上市的 0056：在 2004-02-11～2010-01-04 之間一天一天二分法，找到後記 first_trade_date。 */
	@Test
	void firstClose_earlyEtf_binarySearchesDays() {
		stocks.save(Stock.create("0056", "元大高股息", StockMarket.TWSE, LocalDateTime.now(clock)));
		twse.monthlyByMonth.put(YearMonth.of(2010, 1), month(YearMonth.of(2010, 1), 4, "20.00"));
		earlyDays(LocalDate.of(2007, 12, 26));

		Optional<TwseParser.DailyQuote> first = service.firstCloseOnOrAfter("0056", MI_START);

		assertThat(first).get().extracting(TwseParser.DailyQuote::date).isEqualTo(LocalDate.of(2007, 12, 26));
		assertThat(first.get().close()).isEqualByComparingTo("25.00");
		assertThat(firstTradeDateOf("0056")).isEqualTo(LocalDate.of(2007, 12, 26));
		assertThat(twse.dailyRequests).hasSizeLessThan(20);
	}

	/** 二分法的中點是休市日（春節連假）：往後一天再查，不會當成「還沒上市」。 */
	@Test
	void firstClose_earlyEtf_skipsHolidays() {
		stocks.save(Stock.create("0056", "元大高股息", StockMarket.TWSE, LocalDateTime.now(clock)));
		twse.monthlyByMonth.put(YearMonth.of(2010, 1), month(YearMonth.of(2010, 1), 4, "20.00"));
		earlyDays(LocalDate.of(2007, 12, 26));
		LocalDate firstMid = MI_START.plusDays(java.time.temporal.ChronoUnit.DAYS.between(MI_START, STOCK_DAY_START) / 2);
		for (int i = 0; i < 4; i++) {
			twse.dailyByDate.remove(firstMid.plusDays(i));
		}

		Optional<TwseParser.DailyQuote> first = service.firstCloseOnOrAfter("0056", MI_START);

		assertThat(twse.dailyRequests).contains(firstMid, firstMid.plusDays(1));
		assertThat(first).get().extracting(TwseParser.DailyQuote::date).isEqualTo(LocalDate.of(2007, 12, 26));
	}

	/**
	 * 成交量小的 ETF：上市頭兩天、之後每週三都沒成交（每日收盤行情有這一列，收盤價是「--」）。
	 * 不會 NPE，起點是上市後第一個有成交的日子（code review 2026-12-19 I-1）。
	 */
	@Test
	void firstClose_earlyEtf_daysWithoutTrades() {
		stocks.save(Stock.create("0056", "元大高股息", StockMarket.TWSE, LocalDateTime.now(clock)));
		twse.monthlyByMonth.put(YearMonth.of(2010, 1), month(YearMonth.of(2010, 1), 4, "20.00"));
		LocalDate listed = LocalDate.of(2007, 12, 26);
		earlyDays(listed);
		for (LocalDate d = listed; d.isBefore(STOCK_DAY_START); d = d.plusDays(1)) {
			if (d.getDayOfWeek() == java.time.DayOfWeek.WEDNESDAY || d.isBefore(LocalDate.of(2007, 12, 28))) {
				twse.dailyByDate.put(d, miIndex(d, "0050 50.00", "0056 --"));
			}
		}

		Optional<TwseParser.DailyQuote> first = service.firstCloseOnOrAfter("0056", MI_START);

		assertThat(first).get().extracting(TwseParser.DailyQuote::date).isEqualTo(LocalDate.of(2007, 12, 28));
		assertThat(first.get().close()).isEqualByComparingTo("25.00");
		assertThat(firstTradeDateOf("0056")).isEqualTo(LocalDate.of(2007, 12, 28));
	}

	/**
	 * 2007 年上市、但 2010-01-04 剛好沒成交（STOCK_DAY 2010-01 第一筆是 01-05）：還是走 2004 年起的每日二分法，
	 * 不會把起點誤判成 2010-01-05（code review 2026-12-19 M-2）。
	 */
	@Test
	void firstClose_earlyEtf_noTradeOn20100104() {
		stocks.save(Stock.create("0056", "元大高股息", StockMarket.TWSE, LocalDateTime.now(clock)));
		twse.monthlyByMonth.put(YearMonth.of(2010, 1), month(YearMonth.of(2010, 1), 5, "20.00"));
		earlyDays(LocalDate.of(2007, 12, 26));
		twse.dailyByDate.put(STOCK_DAY_START, miIndex(STOCK_DAY_START, "0050 50.00", "0056 --"));

		Optional<TwseParser.DailyQuote> first = service.firstCloseOnOrAfter("0056", MI_START);

		assertThat(first).get().extracting(TwseParser.DailyQuote::date).isEqualTo(LocalDate.of(2007, 12, 26));
	}

	/** 2010-01 STOCK_DAY 沒有成交（2010 年以後才上市）：照原本的月二分法，不查每日收盤行情。 */
	@Test
	void firstClose_etfListedAfter2010_unchanged() {
		stocks.save(Stock.create("00878", "國泰永續高股息", StockMarket.TWSE, LocalDateTime.now(clock)));
		twse.dailyByDate.put(MI_START, miIndex(MI_START, "0050 48.37"));
		tradedFrom(YearMonth.of(2020, 7), 20, "15.00");

		Optional<TwseParser.DailyQuote> first = service.firstCloseOnOrAfter("00878", MI_START);

		assertThat(first).get().extracting(TwseParser.DailyQuote::date).isEqualTo(LocalDate.of(2020, 7, 20));
		assertThat(twse.dailyRequests).isEmpty();
	}

	/** 本機已經有 2004-02-11 的收盤價：不向官方請求。 */
	@Test
	void firstClose_storedPriceAtMiStart_noRequest() {
		stocks.save(Stock.create("0050", "元大台灣50", StockMarket.TWSE, LocalDateTime.now(clock)));
		jdbc.update("INSERT INTO stock_price (stock_id, trade_date, close_price) SELECT id, ?, 48.37 FROM stock "
				+ "WHERE code = '0050'", MI_START);

		Optional<TwseParser.DailyQuote> first = service.firstCloseOnOrAfter("0050", MI_START);

		assertThat(first).get().extracting(TwseParser.DailyQuote::date).isEqualTo(MI_START);
		assertThat(first.get().close()).isEqualByComparingTo("48.37");
		assertThat(twse.monthlyRequests).isEmpty();
		assertThat(twse.dailyRequests).isEmpty();
	}

}
