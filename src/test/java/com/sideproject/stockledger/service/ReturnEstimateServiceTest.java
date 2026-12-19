package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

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
import com.sideproject.stockledger.calculator.PriceAdjustment;
import com.sideproject.stockledger.calculator.ReturnEstimateCalculator;
import com.sideproject.stockledger.dto.ProjectionForm;
import com.sideproject.stockledger.dto.ReturnEstimateView;
import com.sideproject.stockledger.dto.StockReturnView;
import com.sideproject.stockledger.entity.AdjustmentSource;
import com.sideproject.stockledger.entity.PriceAdjustmentFetch;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockMarket;
import com.sideproject.stockledger.repository.PriceAdjustmentFetchRepository;
import com.sideproject.stockledger.repository.StockRepository;

/** 報酬計算機的 Service（spec 5.7，DR-102）。 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ TestcontainersConfig.class, FakeTwseConfig.class })
class ReturnEstimateServiceTest {

	@Autowired
	private ReturnEstimateService service;

	@Autowired
	private FakeTwseConfig.FakeTwseClient twse;

	@Autowired
	private StockRepository stocks;

	@Autowired
	private PriceAdjustmentFetchRepository fetches;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private Clock clock;

	private LocalDate today;

	@BeforeEach
	void setUp() {
		clean();
		today = LocalDate.now(clock);
		twse.monthly = "{}";
		twse.tpexMonthly = "{}";
		twse.failure = null;
		twse.tpexFailure = null;
	}

	@AfterEach
	void clean() {
		for (String table : new String[] { "price_adjustment_event", "price_adjustment_fetch", "cash_movement_revision",
				"cash_movement", "source_allocation", "trade_revision", "trade", "pledge_collateral",
				"auto_split_record", "stock_split_announcement", "stock_price", "dividend", "price_update_log",
				"stock" }) {
			jdbc.update("DELETE FROM " + table);
		}
		twse.monthlyByMonth.clear();
		twse.tpexMonthlyByMonth.clear();
		twse.monthlyRequests.clear();
		twse.monthlyByMonth.clear();
		twse.tpexMonthlyByMonth.clear();
		twse.monthlyCalls = 0;
		twse.tpexMonthlyCalls = 0;
		twse.dailyByDate.clear();
		twse.dailyRequests.clear();
	}

	/** 每個來源都抓到今天：可以從股票帶入。 */
	private void markReady() {
		for (AdjustmentSource source : AdjustmentSource.values()) {
			if (source.yearly()) {
				for (int year = source.firstDate().getYear(); year <= today.getYear(); year++) {
					fetches.save(PriceAdjustmentFetch.of(source, year,
							year == today.getYear() ? today : LocalDate.of(year, 12, 31)));
				}
			}
			else {
				fetches.save(PriceAdjustmentFetch.of(source, today.getYear(), today));
			}
		}
	}

	private Long stock(String code, StockMarket market) {
		return stocks.save(Stock.create(code, code + "名稱", market, LocalDateTime.now(clock))).getId();
	}

	private void price(Long stockId, LocalDate date, String close) {
		jdbc.update("INSERT INTO stock_price (stock_id, trade_date, close_price) VALUES (?, ?, ?)", stockId, date,
				new BigDecimal(close));
	}

	/** from 到這個月每個月都有成交（每月 day 號）；上市。 */
	private void tradedFrom(YearMonth from, int day, String close) {
		for (YearMonth m = from; !m.isAfter(YearMonth.now(clock)); m = m.plusMonths(1)) {
			twse.monthlyByMonth.put(m, FirstTradeServiceTest.month(m, day, close));
		}
	}

	@Test
	void estimate_etfFromListing() {
		markReady();
		Long id = stock("00929", StockMarket.TWSE);
		price(id, today, "21.30");
		tradedFrom(YearMonth.of(2023, 7), 12, "15.00");
		jdbc.update("INSERT INTO price_adjustment_event (stock_id, event_date, kind, pre_close, ref_price, source, fetched_at) "
				+ "VALUES (?, '2024-07-16', 'EX_RIGHT', 20.00, 19.00, 'TWSE_EX_RIGHT', ?)", id, LocalDateTime.now(clock));

		ReturnEstimateView view = service.view(new ProjectionForm("00929", null, null, null, null), true, true);

		StockReturnView s = view.stock();
		assertThat(s.problem()).isNull();
		assertThat(s.start()).isEqualTo(LocalDate.of(2023, 7, 12));
		assertThat(s.end()).isEqualTo(today);
		assertThat(s.note()).isNull();
		assertThat(s.tpex()).isFalse();
		BigDecimal expected = ReturnEstimateCalculator.historical(LocalDate.of(2023, 7, 12), new BigDecimal("15.00"), today,
				new BigDecimal("21.30"), List.of(new PriceAdjustment(LocalDate.of(2024, 7, 16), new BigDecimal("20.00"),
						new BigDecimal("19.00"))))
			.annualizedPercent();
		assertThat(view.suggestedRate()).isEqualByComparingTo(expected);
		assertThat(view.form().ratePercent()).isEqualByComparingTo(expected);
	}

	@Test
	void estimate_oldStockFromFloor() {
		markReady();
		Long id = stock("2330", StockMarket.TWSE);
		price(id, today, "1000.00");
		twse.monthlyByMonth.put(YearMonth.of(2011, 1), FirstTradeServiceTest.month(YearMonth.of(2011, 1), 3, "75.00"));

		StockReturnView s = service.stockReturn("2330");

		assertThat(s.problem()).isNull();
		assertThat(s.start()).isEqualTo(LocalDate.of(2011, 1, 3));
		assertThat(s.note()).isEqualTo("2011 年以前上市；官方資料最早只到 2011 年，所以從 2011-01-03 起算");
	}

/** 上市 ETF（DR-104）：2010 年以前用證交所每日收盤行情，最早到 2004-02-11；2003 年上市的 0050 從那天起算。 */
	@Test
	void estimate_twseEtfFromMiIndexStart() {
		markReady();
		Long id = stock("0050", StockMarket.TWSE);
		price(id, today, "90.00");
		tradedFrom(YearMonth.of(2010, 1), 4, "55.00");
		LocalDate miStart = LocalDate.of(2004, 2, 11);
		twse.dailyByDate.put(miStart, FirstTradeServiceTest.miIndex(miStart, "0050 48.37"));

		StockReturnView s = service.stockReturn("0050");

		assertThat(s.problem()).isNull();
		assertThat(s.start()).isEqualTo(miStart);
		assertThat(s.note()).isEqualTo("2004 年以前上市；官方資料最早只到 2004 年，所以從 2004-02-11 起算");
	}

	@Test
	void estimate_tpexFlag() {
		markReady();
		Long id = stock("6488", StockMarket.TPEX);
		price(id, today, "500.00");
		twse.tpexMonthlyByMonth.put(YearMonth.of(2013, 1), """
				{"tables":[{"data":[["102/01/02","1,000","10,000","100.00","100.00","100.00","100.00","+0.00","10"]]}],"stat":"ok"}
				""");

		StockReturnView s = service.stockReturn("6488");

		assertThat(s.problem()).isNull();
		assertThat(s.start()).isEqualTo(LocalDate.of(2013, 1, 2));
		assertThat(s.tpex()).isTrue();
		assertThat(s.marketLabel()).isEqualTo("上櫃");
	}

	@Test
	void estimate_underOneYear() {
		markReady();
		Long id = stock("009816", StockMarket.TWSE);
		price(id, today, "10.52");
		tradedFrom(YearMonth.now(clock).minusMonths(3), 1, "10.00");

		ReturnEstimateView view = service.view(new ProjectionForm("009816", null, null, null, null), true, true);

		assertThat(view.stock().problem()).isNull();
		assertThat(view.stock().result().annualizedPercent()).isNull();
		assertThat(view.suggestedRate()).isNull();
		assertThat(view.form().ratePercent()).isNull();
	}

	@Test
	void estimate_notReady() {
		stock("0050", StockMarket.TWSE);

		assertThat(service.stockReturn("0050").problem()).isEqualTo("歷史資料還在準備，完成前不能從股票帶入");
	}

	@Test
	void estimate_noLatestPrice() {
		markReady();
		stock("0050", StockMarket.TWSE);

		assertThat(service.stockReturn("0050").problem()).isEqualTo("查不到收盤價，算不出來");
	}

	@Test
	void estimate_unknownStock() {
		assertThat(service.stockReturn("9999").problem()).isEqualTo("股票清單裡沒有 9999");
	}

	@Test
	void estimate_officialSiteDown() {
		markReady();
		stock("0050", StockMarket.TWSE);
		twse.failure = new IllegalStateException("連不上");

		assertThat(service.stockReturn("0050").problem()).isEqualTo("暫時抓不到證交所／櫃買中心的資料，請稍後再試");
	}

	@Test
	void view_projectsWithoutStock() {
		ReturnEstimateView view = service.view(
				new ProjectionForm(null, new BigDecimal("10"), 20, new BigDecimal("100000"), null), false, true);

		assertThat(view.stock()).isNull();
		assertThat(view.projection().value()).isEqualByComparingTo("672750");
	}

	@Test
	void view_invalidInputHasNoProjection() {
		ReturnEstimateView view = service.view(
				new ProjectionForm(null, new BigDecimal("10"), 51, new BigDecimal("100000"), null), false, false);

		assertThat(view.projection()).isNull();
	}

	@Test
	void periodText() {
		assertThat(ReturnEstimateService.periodText(LocalDate.of(2003, 6, 30), LocalDate.of(2026, 12, 18)))
			.isEqualTo("23 年 5 個月");
		assertThat(ReturnEstimateService.periodText(LocalDate.of(2026, 5, 20), LocalDate.of(2026, 12, 18)))
			.isEqualTo("6 個月");
	}

}
