package com.sideproject.stockledger.service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockKind;
import com.sideproject.stockledger.entity.StockMarket;
import com.sideproject.stockledger.repository.StockRepository;

/**
 * 報酬計算機的起點（spec 5.7-2，DR-102）：資料起點 floor 以後，這檔股票第一個有成交的日子。
 *
 * <p>floor 那個月就有成交：floor 以前就上市，回 floor 以後第一天，不記錄。
 * 否則在 floor～這個月之間用二分法找「有成交、前一個月沒成交」的月份；中間停牌的月份會讓二分法停在復牌那個月，
 * 所以找到後再往前查最多 6 個月，有成交就在更早的範圍重找。找到的日子存進 stock.first_trade_date，之後不用再找。
 * 每次向官方請求之間停 request-pause（證交所太頻繁會暫時擋 IP，DR-083）。
 *
 * <p>上市股票 2010 年以前（DR-104）：證交所個股日成交資訊（STOCK_DAY）最早只到 2010-01-04，更早的用每日收盤行情（MI_INDEX）
 * 一天一天查，最早 2004-02-11。2010-01 的第一筆是 2010-01-04（2010 年以前就上市）才走這條路：floor 那天（休市就往後找開市日）
 * 有成交就回那天；否則在 floor～2010-01-04 之間對「日子」二分法，中點休市就往後一天。
 */
@Service
public class FirstTradeService {

	/** 停牌通常不超過這麼久；超過的話起點可能抓到復牌那個月（已知限制）。 */
	static final int SUSPENSION_LOOKBACK_MONTHS = 6;

	/** 證交所個股日成交資訊（STOCK_DAY）最早的一天（2026-12-18 實測）。 */
	public static final LocalDate STOCK_DAY_START = LocalDate.of(2010, 1, 4);

	/** 證交所每日收盤行情（MI_INDEX）最早的一天（更早回「查詢日期小於93年2月11日」，2026-12-19 實測）。 */
	public static final LocalDate MI_INDEX_START = LocalDate.of(2004, 2, 11);

	/** 背景準備用的名單：這天的每日收盤行情上有的上市 ETF 才可能在 2010 年以前上市。 */
	static final LocalDate EARLY_LIST_DAY = LocalDate.of(2009, 12, 31);

	private static final Logger log = LoggerFactory.getLogger(FirstTradeService.class);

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
		Pacer pacer = new Pacer();
		Months months = new Months(stockCode, pacer);
		LocalDate known = stock.getFirstTradeDate();
		if (known != null && !known.isBefore(floor)) {
			// 之前找過：本機有那天的收盤價就不再向官方請求
			Optional<java.math.BigDecimal> close = market.closeOn(stockCode, known);
			if (close.isPresent()) {
				return Optional.of(new TwseParser.DailyQuote(stockCode, null, known, close.get()));
			}
		}
		if (stock.getMarket() == StockMarket.TWSE && floor.isBefore(STOCK_DAY_START)) {
			Optional<BigDecimal> stored = market.storedClose(stockCode, floor);
			if (stored.isPresent()) {
				return Optional.of(new TwseParser.DailyQuote(stockCode, null, floor, stored.get()));
			}
			Optional<TwseParser.DailyQuote> jan2010 = months.closes(YearMonth.from(STOCK_DAY_START)).stream().findFirst();
			Days days = new Days(pacer);
			// 2010-01-04 已經上市：那天有成交，或那天的每日收盤行情有這一列（只是沒成交，code review M-2）
			if (jan2010.isPresent() && (jan2010.get().date().equals(STOCK_DAY_START)
					|| days.listed(STOCK_DAY_START, stockCode))) {
				return Optional.of(earlyFirstClose(stockCode, floor, jan2010.get(), days));
			}
			// 2010-01-04 還沒有成交：2010 年以後才上市，照原本的月二分法
			floor = STOCK_DAY_START;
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
		first.ifPresent(q -> saveFirstTradeDate(stockCode, q.date()));
		return first;
	}

	/**
	 * 背景準備（DR-104）：2009-12-31 每日收盤行情上有的上市 ETF（含債券 ETF），還沒找過起點的都找一次，
	 * 之後報酬計算機就不用等。一檔失敗記 log、繼續下一檔。回這次新找到起點的檔數。
	 */
	public int prepareEarlyTwseEtfs() {
		Optional<List<TwseParser.DailyQuote>> listed = market.dayQuotes(EARLY_LIST_DAY);
		if (listed.isEmpty()) {
			return 0;
		}
		Set<String> codes = new HashSet<>();
		listed.get().forEach(q -> codes.add(q.code()));
		int found = 0;
		for (Stock s : stocks.findAll()) {
			if (s.getMarket() != StockMarket.TWSE || s.getKind() == StockKind.STOCK || !codes.contains(s.getCode())
					|| s.getFirstTradeDate() != null || market.storedClose(s.getCode(), MI_INDEX_START).isPresent()) {
				continue;
			}
			sleep();
			try {
				if (firstCloseOnOrAfter(s.getCode(), MI_INDEX_START).isPresent()) {
					found++;
				}
			}
			catch (RuntimeException ex) {
				log.warn("{} 找不到 2004 年以後的起點", s.getCode(), ex);
			}
		}
		return found;
	}

	/**
	 * 2010 年以前上市的股票：floor～2010-01-04 之間上市後第一個有成交的日子。jan2010 是 2010 年 1 月第一筆成交（已知有成交）。
	 * 二分法看的是「每日收盤行情有沒有這一列」（上市以後就一直有），不是「那天有沒有成交」：成交量小的 ETF 上市後也會有
	 * 沒成交的日子，用成交判斷會找錯（code review 2026-12-19 I-1）。找到上市日再往後找第一個有成交的日子。
	 */
	private TwseParser.DailyQuote earlyFirstClose(String code, LocalDate floor, TwseParser.DailyQuote jan2010, Days days) {
		Optional<LocalDate> start = days.firstOpen(floor, STOCK_DAY_START);
		boolean listedAtFloor = start.isPresent() && days.listed(start.get(), code);
		// lo 是開市但還沒上市的日子、listed 是已知上市最早的開市日；[limit, listed) 之間都是休市日
		LocalDate listed = STOCK_DAY_START;
		if (listedAtFloor) {
			listed = start.get();
		}
		else if (start.isPresent()) {
			LocalDate lo = start.get();
			LocalDate limit = STOCK_DAY_START;
			while (lo.until(limit, java.time.temporal.ChronoUnit.DAYS) > 1) {
				LocalDate mid = lo.plusDays(lo.until(limit, java.time.temporal.ChronoUnit.DAYS) / 2);
				Optional<LocalDate> open = days.firstOpen(mid, limit);
				if (open.isEmpty()) {
					limit = mid;
					continue;
				}
				if (days.listed(open.get(), code)) {
					listed = open.get();
					limit = listed;
				}
				else {
					lo = open.get();
				}
			}
		}
		TwseParser.DailyQuote best = jan2010;
		for (LocalDate d = listed; d.isBefore(STOCK_DAY_START);) {
			Optional<LocalDate> open = days.firstOpen(d, STOCK_DAY_START);
			if (open.isEmpty()) {
				break;
			}
			Optional<TwseParser.DailyQuote> q = days.quoteOf(open.get(), code);
			if (q.isPresent()) {
				best = q.get();
				break;
			}
			d = open.get().plusDays(1);
		}
		market.storeClose(code, best);
		if (!listedAtFloor) {
			saveFirstTradeDate(code, best.date());
		}
		// floor 以前就上市：不記 first_trade_date（下次查本機收盤價就好）
		return best;
	}

	private void saveFirstTradeDate(String stockCode, LocalDate date) {
		transaction.executeWithoutResult(status -> stocks.findByCode(stockCode).ifPresent(s -> {
			s.setFirstTradeDate(date);
			stocks.save(s);
		}));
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
		private final Pacer pacer;
		private final Map<YearMonth, List<TwseParser.DailyQuote>> cache = new HashMap<>();

		Months(String code, Pacer pacer) {
			this.code = code;
			this.pacer = pacer;
		}

		boolean has(YearMonth month) {
			return !closes(month).isEmpty();
		}

		List<TwseParser.DailyQuote> closes(YearMonth month) {
			List<TwseParser.DailyQuote> cached = cache.get(month);
			if (cached != null) {
				return cached;
			}
			pacer.beforeRequest();
			List<TwseParser.DailyQuote> quotes = market.monthCloses(code, month);
			cache.put(month, quotes);
			return quotes;
		}

	}

	/** 每日收盤行情：同一次查詢裡每天只抓一次；週末不查（一定休市）。 */
	private final class Days {

		private final Pacer pacer;
		private final Map<LocalDate, Optional<List<TwseParser.DailyQuote>>> cache = new HashMap<>();

		Days(Pacer pacer) {
			this.pacer = pacer;
		}

		/** [from, limit) 之間第一個開市日；都休市回空。 */
		Optional<LocalDate> firstOpen(LocalDate from, LocalDate limit) {
			for (LocalDate d = from; d.isBefore(limit); d = d.plusDays(1)) {
				if (d.getDayOfWeek().getValue() >= 6) {
					continue;
				}
				if (quotes(d).isPresent()) {
					return Optional.of(d);
				}
			}
			return Optional.empty();
		}

		/** 那天這檔有成交（收盤價大於 0）的收盤；沒成交時收盤價是 null（「--」）。 */
		Optional<TwseParser.DailyQuote> quoteOf(LocalDate day, String code) {
			return quotes(day).flatMap(list -> list.stream()
				.filter(q -> q.code().equals(code) && q.close() != null && q.close().signum() > 0)
				.findFirst());
		}

		/** 那天的每日收盤行情有這一列（已經上市，不管有沒有成交）；休市回 false。 */
		boolean listed(LocalDate day, String code) {
			return quotes(day).map(list -> list.stream().anyMatch(q -> q.code().equals(code))).orElse(false);
		}

		private Optional<List<TwseParser.DailyQuote>> quotes(LocalDate day) {
			Optional<List<TwseParser.DailyQuote>> cached = cache.get(day);
			if (cached != null) {
				return cached;
			}
			pacer.beforeRequest();
			Optional<List<TwseParser.DailyQuote>> fetched = market.dayQuotes(day);
			cache.put(day, fetched);
			return fetched;
		}

	}

	/** 同一次查詢的請求之間停一下（第一次不停）。 */
	private final class Pacer {

		private boolean requested;

		void beforeRequest() {
			if (requested) {
				sleep();
			}
			requested = true;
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
