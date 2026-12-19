package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.sideproject.stockledger.entity.TradeType;

/**
 * 持股股數對帳（DR-092 第 4 階段）：帳上股數和券商庫存不一樣時，找出「可能漏記」的公告。純 Java、不依賴 Spring。
 * <p>
 * 只列出可能的原因、帶使用者去補那一筆；<b>不推算差幾股、也不自動補交易</b>：配股股數要照券商入帳的，
 * 股數錯通常是漏記，補一筆假交易會讓成本和報酬率錯（使用者 2026-12-16 決定）。
 */
public final class ShareCheckCalculator {

	/** 配股入帳通常在除權後一、兩個月；這段期間內有配股交易就當作已經記了。 */
	static final int STOCK_DIVIDEND_WINDOW_DAYS = 90;

	/** 分割、面額變更的交易日期和公告的恢復買賣日相差這幾天內，就當作已經記了。 */
	static final int SPLIT_WINDOW_DAYS = 30;

	private ShareCheckCalculator() {
	}

	/** 有配股的除權：除權日與每股配股（公告上的數字，照原樣顯示）。 */
	public record StockDividend(LocalDate exDate, BigDecimal ratio) {
	}

	/** 分割或面額變更公告：恢復買賣日與比例。 */
	public record Split(LocalDate date, BigDecimal ratio) {
	}

	/** 可能漏記的一項：配股或分割、日期、公告上的比例。 */
	public record Cause(TradeType type, LocalDate date, BigDecimal ratio) {
	}

	/**
	 * @param difference 券商 − 帳上（正數＝帳上少記）
	 * @param causes     可能漏記的配股、分割（舊的在前）；股數一樣時為空
	 */
	public record Result(long difference, List<Cause> causes) {

		public boolean matches() {
			return difference == 0;
		}

	}

	/**
	 * @param trades         這個使用者沒作廢的交易（會只看 stockId 這一檔）
	 * @param brokerShares   券商庫存（含質押中的）
	 * @param stockDividends 這檔的配股除權
	 * @param splits         這檔的分割、面額變更公告
	 * @param today          今天：還沒到的公告不算
	 */
	public static Result check(List<TradeEvent> trades, Long stockId, long brokerShares,
			List<StockDividend> stockDividends, List<Split> splits, LocalDate today) {
		long ledger = PortfolioCalculator.sharesOn(trades, stockId, today);
		long difference = brokerShares - ledger;
		if (difference == 0) {
			return new Result(0, List.of());
		}
		List<Cause> causes = new ArrayList<>();
		for (StockDividend d : stockDividends) {
			if (d.ratio() == null || d.ratio().signum() <= 0 || d.exDate().isAfter(today)
					|| PortfolioCalculator.sharesOn(trades, stockId, d.exDate().minusDays(1)) <= 0
					|| recorded(trades, stockId, TradeType.STOCK_DIVIDEND, d.exDate(),
							d.exDate().plusDays(STOCK_DIVIDEND_WINDOW_DAYS))) {
				continue;
			}
			causes.add(new Cause(TradeType.STOCK_DIVIDEND, d.exDate(), d.ratio()));
		}
		for (Split s : splits) {
			if (s.date() == null || s.date().isAfter(today)
					|| PortfolioCalculator.sharesOn(trades, stockId, s.date().minusDays(1)) <= 0
					|| recorded(trades, stockId, TradeType.SPLIT, s.date().minusDays(SPLIT_WINDOW_DAYS),
							s.date().plusDays(SPLIT_WINDOW_DAYS))) {
				continue;
			}
			causes.add(new Cause(TradeType.SPLIT, s.date(), s.ratio()));
		}
		causes.sort(Comparator.comparing(Cause::date));
		return new Result(difference, List.copyOf(causes));
	}

	private static boolean recorded(List<TradeEvent> trades, Long stockId, TradeType type, LocalDate from,
			LocalDate to) {
		return trades.stream()
			.anyMatch(t -> t.stockId().equals(stockId) && t.type() == type && !t.date().isBefore(from)
					&& !t.date().isAfter(to));
	}

}
