package com.sideproject.stockledger.service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.repository.StockRepository;

/**
 * 報酬計算機的起點（spec 5.7-2，DR-102）：資料起點 floor 以後，這檔股票第一個有成交的日子。
 *
 * <p>floor 那個月就有成交：floor 以前就上市，回 floor 以後第一天，不記錄。
 * 否則在 floor～這個月之間用二分法找「有成交、前一個月沒成交」的月份；中間停牌的月份會讓二分法停在復牌那個月，
 * 所以找到後再往前查最多 6 個月，有成交就在更早的範圍重找。找到的日子存進 stock.first_trade_date，之後不用再找。
 * 每次向官方請求之間停 request-pause（證交所太頻繁會暫時擋 IP，DR-083）。
 */
@Service
public class FirstTradeService {

	/** 停牌通常不超過這麼久；超過的話起點可能抓到復牌那個月（已知限制）。 */
	static final int SUSPENSION_LOOKBACK_MONTHS = 6;

	private final MarketDataService market;
	private final StockRepository stocks;
	private final TransactionTemplate transaction;
	private final Clock clock;
	private final Duration pause;

	public FirstTradeService(MarketDataService market, StockRepository stocks, TransactionTemplate transaction,
			Clock clock, @Value("${app.market.request-pause:PT5S}") Duration pause) {
		this.market = market;
		this.stocks = stocks;
		this.transaction = transaction;
		this.clock = clock;
		this.pause = pause;
	}

	/** floor 以後第一個有成交的日子與收盤價；整段都沒有成交回空。抓不到官方資料丟 MarketDataUnavailableException。 */
	public Optional<TwseParser.DailyQuote> firstCloseOnOrAfter(String stockCode, LocalDate floor) {
		Stock stock = stocks.findByCode(stockCode)
			.orElseThrow(() -> new IllegalArgumentException("股票清單裡沒有 " + stockCode));
		Months months = new Months(stockCode);
		LocalDate known = stock.getFirstTradeDate();
		if (known != null && !known.isBefore(floor)) {
			// 之前找過：本機有那天的收盤價就不再向官方請求
			Optional<java.math.BigDecimal> close = market.closeOn(stockCode, known);
			if (close.isPresent()) {
				return Optional.of(new TwseParser.DailyQuote(stockCode, null, known, close.get()));
			}
		}
		YearMonth floorMonth = YearMonth.from(floor);
		YearMonth thisMonth = YearMonth.now(clock);
		if (months.has(floorMonth)) {
			// floor 以前就上市：floor 那個月（或之後）第一個交易日
			for (YearMonth m = floorMonth; !m.isAfter(thisMonth); m = m.plusMonths(1)) {
				Optional<TwseParser.DailyQuote> first = firstOnOrAfter(months.closes(m), floor);
				if (first.isPresent()) {
					return first;
				}
			}
			return Optional.empty();
		}
		if (!months.has(thisMonth)) {
			return Optional.empty();
		}
		YearMonth candidate = search(months, floorMonth, thisMonth);
		boolean moved = true;
		while (moved) {
			moved = false;
			for (int k = 1; k <= SUSPENSION_LOOKBACK_MONTHS; k++) {
				YearMonth earlier = candidate.minusMonths(k);
				if (!earlier.isAfter(floorMonth)) {
					break;
				}
				if (months.has(earlier)) {
					candidate = search(months, floorMonth, earlier);
					moved = true;
					break;
				}
			}
		}
		Optional<TwseParser.DailyQuote> first = months.closes(candidate).stream().findFirst();
		first.ifPresent(q -> transaction.executeWithoutResult(status -> stocks.findByCode(stockCode).ifPresent(s -> {
			s.setFirstTradeDate(q.date());
			stocks.save(s);
		})));
		return first;
	}

	/** noData 那個月沒成交、hasData 那個月有成交：找中間第一個有成交的月份（假設有成交以後就一直有）。 */
	private static YearMonth search(Months months, YearMonth noData, YearMonth hasData) {
		YearMonth lo = noData;
		YearMonth hi = hasData;
		while (lo.until(hi, java.time.temporal.ChronoUnit.MONTHS) > 1) {
			YearMonth mid = lo.plusMonths(lo.until(hi, java.time.temporal.ChronoUnit.MONTHS) / 2);
			if (months.has(mid)) {
				hi = mid;
			}
			else {
				lo = mid;
			}
		}
		return hi;
	}

	private static Optional<TwseParser.DailyQuote> firstOnOrAfter(List<TwseParser.DailyQuote> quotes, LocalDate date) {
		return quotes.stream().filter(q -> !q.date().isBefore(date)).findFirst();
	}

	/** 同一次查詢裡每個月只向官方抓一次；請求之間停一下。 */
	private final class Months {

		private final String code;
		private final Map<YearMonth, List<TwseParser.DailyQuote>> cache = new HashMap<>();

		Months(String code) {
			this.code = code;
		}

		boolean has(YearMonth month) {
			return !closes(month).isEmpty();
		}

		List<TwseParser.DailyQuote> closes(YearMonth month) {
			List<TwseParser.DailyQuote> cached = cache.get(month);
			if (cached != null) {
				return cached;
			}
			if (!cache.isEmpty()) {
				sleep();
			}
			List<TwseParser.DailyQuote> quotes = market.monthCloses(code, month);
			cache.put(month, quotes);
			return quotes;
		}

	}

	private void sleep() {
		if (pause.isZero()) {
			return;
		}
		try {
			Thread.sleep(pause);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new MarketDataUnavailableException("找第一個交易日被中斷", ex);
		}
	}

}
