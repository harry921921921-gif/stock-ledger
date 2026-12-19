package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.stream.IntStream;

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
import com.sideproject.stockledger.dto.AdjustmentProgress;
import com.sideproject.stockledger.entity.AdjustmentSource;
import com.sideproject.stockledger.entity.PriceAdjustmentFetch;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockMarket;
import com.sideproject.stockledger.repository.PriceAdjustmentFetchRepository;
import com.sideproject.stockledger.repository.StockRepository;

/** 報酬計算機的歷史資料背景準備（spec 7.1-8，DR-101、DR-102）。 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ TestcontainersConfig.class, FakeTwseConfig.class })
class PriceAdjustmentServiceTest {

	/** 證交所 ETF 分割結果表：0050 在清單裡，9999 不在。 */
	private static final String TWSE_SPLITS = """
			{"stat":"OK","fields":["恢復買賣日期","ETF代號","名稱","分割(反分割)","停止買賣前收盤價格","恢復買賣參考價"],
			"data":[["114/06/18","0050","元大台灣50","分割","188.65","47.16"],["114/06/18","9999","不在清單","分割","20.00","10.00"]]}
			""";

	private static final String TPEX_REDUCTIONS = """
			{"tables":[{"fields":["恢復買賣日期","股票代號","名稱","最後交易日之收盤價格","減資恢復買賣開始日參考價格"],
			"data":[["1050108","3623","富晶通","43.80","66.00"]]}],"stat":"ok"}
			""";

	@Autowired
	private PriceAdjustmentService service;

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

	private int thisYear;

	@BeforeEach
	void setUp() {
		clean();
		twse.resetAdjustments();
		twse.twseEtfSplitResults = TWSE_SPLITS;
		twse.tpexReductionResults = TPEX_REDUCTIONS;
		thisYear = LocalDate.now(clock).getYear();
		LocalDateTime now = LocalDateTime.now(clock);
		stocks.save(Stock.create("0050", "元大台灣50", StockMarket.TWSE, now));
		stocks.save(Stock.create("3623", "富晶通", StockMarket.TPEX, now));
	}

	@AfterEach
	void clean() {
		jdbc.update("DELETE FROM price_adjustment_event");
		jdbc.update("DELETE FROM price_adjustment_fetch");
		jdbc.update("DELETE FROM cash_movement_revision");
		jdbc.update("DELETE FROM cash_movement");
		jdbc.update("DELETE FROM source_allocation");
		jdbc.update("DELETE FROM trade_revision");
		jdbc.update("DELETE FROM trade");
		jdbc.update("DELETE FROM pledge_collateral");
		jdbc.update("DELETE FROM auto_split_record");
		jdbc.update("DELETE FROM stock_split_announcement");
		jdbc.update("DELETE FROM stock_price");
		jdbc.update("DELETE FROM dividend");
		jdbc.update("DELETE FROM price_update_log");
		jdbc.update("DELETE FROM stock");
		twse.dailyByDate.clear();
		twse.dailyRequests.clear();
	}

	private int eventCount() {
		return jdbc.queryForObject("SELECT COUNT(*) FROM price_adjustment_event", Integer.class);
	}

	@Test
	void refresh_savesEventsForListedStocksOnly() {
		service.refresh();

		List<String> codes = jdbc.queryForList(
				"SELECT s.code FROM price_adjustment_event e JOIN stock s ON s.id = e.stock_id ORDER BY s.code", String.class);
		assertThat(codes).containsExactly("0050", "3623");
		assertThat(jdbc.queryForMap("SELECT e.pre_close, e.ref_price, e.kind FROM price_adjustment_event e "
				+ "JOIN stock s ON s.id = e.stock_id WHERE s.code = '0050' AND e.event_date = '2025-06-18'"))
			.containsEntry("kind", "SPLIT");
	}

	@Test
	void refresh_twiceDoesNotDuplicate() {
		service.refresh();
		int first = eventCount();

		service.refresh();

		assertThat(eventCount()).isEqualTo(first).isEqualTo(2);
	}

	/** 新安裝時股票清單還沒抓到（或抓失敗）：不記進度，等清單有了再補，不然那些年份永遠是空的。 */
	@Test
	void refresh_emptyStockList_recordsNothing() {
		jdbc.update("DELETE FROM stock");

		assertThat(service.refresh()).isZero();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_adjustment_fetch", Integer.class)).isZero();

		LocalDateTime now = LocalDateTime.now(clock);
		stocks.save(Stock.create("0050", "元大台灣50", StockMarket.TWSE, now));
		service.refresh();
		assertThat(eventCount()).isEqualTo(1);
	}

	/** 準備到一半關機：已經抓完的年份不再抓。 */
	@Test
	void backfill_resumesMissingYearsOnly() {
		for (int year = 2003; year <= 2020; year++) {
			fetches.save(PriceAdjustmentFetch.of(AdjustmentSource.TWSE_EX_RIGHT, year, LocalDate.of(year, 12, 31)));
		}

		service.refresh();

		List<Integer> years = twse.scheduleCalls.stream()
			.filter(c -> c.startsWith("twseHistory "))
			.map(c -> Integer.parseInt(c.substring("twseHistory ".length(), "twseHistory ".length() + 4)))
			.toList();
		assertThat(years).containsExactlyElementsOf(IntStream.rangeClosed(2021, thisYear).boxed().toList());
	}

	@Test
	void refresh_oneSourceFails_othersContinue() {
		twse.twseReductionFailure = new IllegalStateException("連不上證交所");

		service.refresh();

		assertThat(eventCount()).isEqualTo(2);
		assertThat(jdbc.queryForList("SELECT result FROM price_update_log WHERE kind = 'ADJ_TWSE_REDUCTION'", String.class))
			.singleElement()
			.asString()
			.startsWith("失敗");
		assertThat(service.progress().ready()).isFalse();
	}

	@Test
	void progress_readyAfterRefresh() {
		int total = (thisYear - 2003 + 1) + (thisYear - 2007 + 1);
		AdjustmentProgress before = service.progress();
		assertThat(before.ready()).isFalse();
		assertThat(before.running()).isFalse();
		assertThat(before.doneYears()).isZero();
		assertThat(before.totalYears()).isEqualTo(total);

		service.refresh();

		AdjustmentProgress after = service.progress();
		assertThat(after.ready()).isTrue();
		assertThat(after.doneYears()).isEqualTo(total);
	}

	/** 有一年抓失敗（例如逾時）：還沒準備好，不能從股票帶入，不然那年的配息會漏算（2026-12-18 8080 實際發生）。 */
	@Test
	void progress_oneYearMissing_notReady() {
		service.refresh();
		jdbc.update("DELETE FROM price_adjustment_fetch WHERE source = ? AND year = ?", AdjustmentSource.TWSE_EX_RIGHT.name(), 2022);

		AdjustmentProgress progress = service.progress();

		assertThat(progress.ready()).isFalse();
		assertThat(progress.doneYears()).isEqualTo(progress.totalYears() - 1);
	}

	/**
	 * 補完以後（DR-104）：2009-12-31 每日收盤行情上有的上市 ETF 都找好 2004 年以後的起點；之後的上市 ETF（00878）不找。
	 * 第二次只查 2009-12-31 那份名單，已經找好的不再找。
	 */
	@Test
	void refresh_preparesEarlyEtfs() {
		LocalDate miStart = FirstTradeService.MI_INDEX_START;
		LocalDate lastDay = LocalDate.of(2009, 12, 31);
		stocks.save(Stock.create("00878", "國泰永續高股息", StockMarket.TWSE, LocalDateTime.now(clock)));
		twse.dailyByDate.put(lastDay, FirstTradeServiceTest.miIndex(lastDay, "0050 55.00", "2330 64.50"));
		twse.dailyByDate.put(miStart, FirstTradeServiceTest.miIndex(miStart, "0050 48.37"));
		twse.monthlyByMonth.put(YearMonth.of(2010, 1), FirstTradeServiceTest.month(YearMonth.of(2010, 1), 4, "55.00"));
		try {
			service.refresh();

			assertThat(jdbc.queryForObject("SELECT close_price FROM stock_price p JOIN stock s ON s.id = p.stock_id "
					+ "WHERE s.code = '0050' AND p.trade_date = ?", java.math.BigDecimal.class, miStart))
				.isEqualByComparingTo("48.37");
			assertThat(twse.dailyRequests).containsExactly(lastDay, miStart);

			twse.dailyRequests.clear();
			service.refresh();

			assertThat(twse.dailyRequests).containsExactly(lastDay);
		}
		finally {
			twse.dailyByDate.clear();
			twse.dailyRequests.clear();
			twse.monthlyByMonth.clear();
		}
	}

}
