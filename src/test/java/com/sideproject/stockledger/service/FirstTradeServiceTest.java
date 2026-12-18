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

}
