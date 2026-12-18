package com.sideproject.stockledger.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.entity.AdjustmentKind;
import com.sideproject.stockledger.entity.AdjustmentSource;
import com.sideproject.stockledger.entity.PriceAdjustmentEvent;
import com.sideproject.stockledger.entity.PriceAdjustmentFetch;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockMarket;

/** 報酬計算機的價格調整事件共用表（V24，DR-101）。 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfig.class)
class PriceAdjustmentRepositoryTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 18, 14, 30);

	private static final LocalDate START = LocalDate.of(2016, 12, 16);

	private static final LocalDate END = LocalDate.of(2026, 12, 18);

	@Autowired
	private PriceAdjustmentEventRepository events;

	@Autowired
	private PriceAdjustmentFetchRepository fetches;

	@Autowired
	private StockRepository stocks;

	@Autowired
	private TestEntityManager em;

	private Long stockId;

	@BeforeEach
	void setUp() {
		stockId = stocks.save(Stock.create("0050", "元大台灣50", StockMarket.TWSE, NOW)).getId();
	}

	private PriceAdjustmentEvent event(LocalDate date, AdjustmentKind kind) {
		return PriceAdjustmentEvent.of(stockId, date, kind, new BigDecimal("188.6500"), new BigDecimal("47.1600"),
				AdjustmentSource.TWSE_ETF_SPLIT, NOW);
	}

	/** 只取起點之後（不含起點當天）到終點（含）的事件。 */
	@Test
	void findsEventsAfterStartThroughEnd() {
		events.save(event(START.minusDays(1), AdjustmentKind.EX_RIGHT));
		events.save(event(START.plusDays(10), AdjustmentKind.EX_RIGHT));
		events.save(event(END.plusDays(1), AdjustmentKind.EX_RIGHT));
		events.flush();

		List<PriceAdjustmentEvent> found = events
			.findByStockIdAndEventDateAfterAndEventDateLessThanEqualOrderByEventDate(stockId, START, END);

		assertThat(found).extracting(PriceAdjustmentEvent::getEventDate).containsExactly(START.plusDays(10));
	}

	@Test
	void sameStockDateAndKindIsUnique() {
		events.saveAndFlush(event(START, AdjustmentKind.SPLIT));

		assertThatThrownBy(() -> events.saveAndFlush(event(START, AdjustmentKind.SPLIT)))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	/** 同一天除息又恢復買賣：不同種類可以並存。 */
	@Test
	void sameDayDifferentKindsAllowed() {
		events.saveAndFlush(event(START, AdjustmentKind.EX_RIGHT));
		events.saveAndFlush(event(START, AdjustmentKind.SPLIT));

		assertThat(events.existsByStockIdAndEventDateAndKind(stockId, START, AdjustmentKind.EX_RIGHT)).isTrue();
		assertThat(events.existsByStockIdAndEventDateAndKind(stockId, START, AdjustmentKind.SPLIT)).isTrue();
		assertThat(events.existsByStockIdAndEventDateAndKind(stockId, START, AdjustmentKind.REDUCTION)).isFalse();
	}

	@Test
	void fetchRecordIsUniquePerSourceAndYear() {
		fetches.saveAndFlush(PriceAdjustmentFetch.of(AdjustmentSource.TWSE_EX_RIGHT, 2016, LocalDate.of(2016, 12, 31)));

		assertThat(fetches.findBySourceAndYear(AdjustmentSource.TWSE_EX_RIGHT, 2016)).isPresent();
		assertThat(fetches.findBySource(AdjustmentSource.TWSE_EX_RIGHT)).hasSize(1);
		assertThatThrownBy(() -> fetches
			.saveAndFlush(PriceAdjustmentFetch.of(AdjustmentSource.TWSE_EX_RIGHT, 2016, LocalDate.of(2016, 6, 30))))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void stockKeepsFirstTradeDate() {
		Stock stock = stocks.findById(stockId).orElseThrow();
		stock.setFirstTradeDate(LocalDate.of(2003, 6, 30));
		stocks.save(stock);
		em.flush();
		em.clear();

		assertThat(stocks.findById(stockId).orElseThrow().getFirstTradeDate()).isEqualTo(LocalDate.of(2003, 6, 30));
	}

}
