package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.sideproject.stockledger.calculator.ShareCheckCalculator.Result;
import com.sideproject.stockledger.calculator.ShareCheckCalculator.Split;
import com.sideproject.stockledger.calculator.ShareCheckCalculator.StockDividend;
import com.sideproject.stockledger.entity.TradeType;

/** 持股股數對帳（DR-092 第 4 階段）：2330 在 2026-01-05 買 1,000 股，今天 2026-12-17。 */
class ShareCheckCalculatorTest {

	private static final Long STOCK = 1L;
	private static final LocalDate TODAY = LocalDate.parse("2026-12-17");
	private static final TradeEvent BUY = trade(1L, TradeType.BUY, "2026-01-05", STOCK, 1000);

	/** 一樣就不用找原因。 */
	@Test
	void sameShares() {
		Result r = ShareCheckCalculator.check(List.of(BUY), STOCK, 1000,
				List.of(dividend("2026-07-10", "0.05")), List.of(), TODAY);

		assertThat(r.matches()).isTrue();
		assertThat(r.causes()).isEmpty();
	}

	/** 有配股、交易紀錄裡沒有：列出那次配股，差額是券商 − 帳上；不推算差幾股。 */
	@Test
	void missingStockDividend() {
		Result r = ShareCheckCalculator.check(List.of(BUY), STOCK, 1050,
				List.of(dividend("2026-07-10", "0.05")), List.of(), TODAY);

		assertThat(r.difference()).isEqualTo(50);
		assertThat(r.causes()).extracting(c -> c.type(), c -> c.date().toString())
			.containsExactly(tuple(TradeType.STOCK_DIVIDEND, "2026-07-10"));
	}

	/** 除權後 90 天內記過配股：已經記了，不列。 */
	@Test
	void recordedStockDividendNotListed() {
		TradeEvent dividend = trade(2L, TradeType.STOCK_DIVIDEND, "2026-08-20", STOCK, 50);

		Result r = ShareCheckCalculator.check(List.of(BUY, dividend), STOCK, 1100,
				List.of(dividend("2026-07-10", "0.05")), List.of(), TODAY);

		assertThat(r.difference()).isEqualTo(50);
		assertThat(r.causes()).isEmpty();
	}

	/** 除權前一天沒有持股、還沒到的除權、只有現金股利（比例 0）：都不列。 */
	@Test
	void irrelevantNoticesSkipped() {
		Result r = ShareCheckCalculator.check(List.of(BUY), STOCK, 900,
				List.of(dividend("2025-07-10", "0.05"), dividend("2027-01-10", "0.05"), dividend("2026-07-10", "0")),
				List.of(), TODAY);

		assertThat(r.difference()).isEqualTo(-100);
		assertThat(r.causes()).isEmpty();
	}

	/** 分割公告沒有對應的分割交易：列出；前後 30 天內有記就不列。 */
	@Test
	void missingSplit() {
		Split split = new Split(LocalDate.parse("2026-06-15"), new BigDecimal("4"));

		assertThat(ShareCheckCalculator.check(List.of(BUY), STOCK, 4000, List.of(), List.of(split), TODAY).causes())
			.extracting(c -> c.type(), c -> c.ratio())
			.containsExactly(tuple(TradeType.SPLIT, new BigDecimal("4")));
		TradeEvent recorded = trade(3L, TradeType.SPLIT, "2026-06-15", STOCK, 3000);
		assertThat(ShareCheckCalculator.check(List.of(BUY, recorded), STOCK, 4001, List.of(), List.of(split), TODAY)
			.causes()).isEmpty();
	}

	/** 別檔股票的交易不算；原因照日期排。 */
	@Test
	void otherStockIgnoredAndSorted() {
		TradeEvent other = trade(4L, TradeType.STOCK_DIVIDEND, "2026-08-01", 2L, 30);

		Result r = ShareCheckCalculator.check(List.of(BUY, other), STOCK, 1200,
				List.of(dividend("2026-09-10", "0.02")), List.of(new Split(LocalDate.parse("2026-03-02"), BigDecimal.TEN)),
				TODAY);

		assertThat(r.difference()).isEqualTo(200);
		assertThat(r.causes()).extracting(c -> c.type())
			.containsExactly(TradeType.SPLIT, TradeType.STOCK_DIVIDEND);
	}

	private static StockDividend dividend(String exDate, String ratio) {
		return new StockDividend(LocalDate.parse(exDate), new BigDecimal(ratio));
	}

	private static TradeEvent trade(Long id, TradeType type, String date, Long stock, long shares) {
		return new TradeEvent(id, type, LocalDate.parse(date), stock, shares, BigDecimal.ZERO, Map.of());
	}

}
