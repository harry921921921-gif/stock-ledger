package com.sideproject.stockledger.service;

import java.time.Clock;
import java.time.LocalDate;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.sideproject.stockledger.entity.Dividend;
import com.sideproject.stockledger.entity.PriceUpdateLog;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockMarket;
import com.sideproject.stockledger.entity.StockPrice;
import com.sideproject.stockledger.entity.StockSplitAnnouncement;
import com.sideproject.stockledger.repository.DividendRepository;
import com.sideproject.stockledger.repository.PriceUpdateLogRepository;
import com.sideproject.stockledger.repository.StockPriceRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.repository.StockSplitAnnouncementRepository;

/**
 * 證交所與櫃買中心的股價與除權息（spec 7.1、DR-004、DR-024、DR-070）：週一到週五 14:10 抓一次，15:00 補抓沒拿到今天收盤價的那一邊（DR-071）；
 * 啟動時股票清單是空的就全部抓，否則在背景補抓關機漏掉的收盤價（DR-083）。
 * 股價與除權息只從這裡來，不由 AI 抓價或猜數字（CLAUDE.md）。共用資料，沒有 user_id。
 * 抓不到（網路、格式）只寫紀錄、不丟例外，下次排程再試。
 */
@Service
public class MarketDataService {

	private static final Logger log = LoggerFactory.getLogger(MarketDataService.class);

	static final String OK = "成功";

	private final TwseClient twse;
	private final StockRepository stocks;
	private final StockPriceRepository prices;
	private final DividendRepository dividends;
	private final PriceUpdateLogRepository logs;
	private final StockSplitAnnouncementRepository splitAnnouncements;
	private final TransactionTemplate transaction;
	private final TransactionTemplate newTransaction;
	private final Clock clock;
	private final boolean enabled;

	public MarketDataService(TwseClient twse, StockRepository stocks, StockPriceRepository prices,
			DividendRepository dividends, PriceUpdateLogRepository logs,
			StockSplitAnnouncementRepository splitAnnouncements, TransactionTemplate transaction, Clock clock,
			@Value("${app.market.enabled:true}") boolean enabled) {
		this.twse = twse;
		this.stocks = stocks;
		this.prices = prices;
		this.dividends = dividends;
		this.logs = logs;
		this.splitAnnouncements = splitAnnouncements;
		this.transaction = transaction;
		this.newTransaction = new TransactionTemplate(transaction.getTransactionManager());
		this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.clock = clock;
		this.enabled = enabled;
	}

	/**
	 * 啟動時只在股票清單還是空的（新安裝）才全部抓一次，不然要等到下一個平日 14:10 才能選股票（DR-070）；
	 * 已經有股票就在背景補抓關機那幾天漏掉的收盤價（DR-083），不拖慢啟動。測試關掉（app.market.enabled=false）。
 * 排在其他啟動工作前面：配息、價格調整事件都要先有股票清單。
	 */
	@EventListener(ApplicationReadyEvent.class)
	@Order(Ordered.HIGHEST_PRECEDENCE)
	public void onStartup() {
		if (!enabled) {
			return;
		}
		if (stocks.count() == 0) {
			refreshAll();
			return;
		}
		Thread.ofVirtual().name("price-backfill").start(() -> {
			try {
				backfillMissing(BACKFILL_PAUSE);
			}
			catch (RuntimeException ex) {
				log.warn("開機補抓收盤價失敗", ex);
			}
		});
	}

	/** 開機補抓最多往回幾天（DR-083）。 */
	static final int BACKFILL_MAX_DAYS = 31;

	/** 開機補抓每次查詢至少間隔多久：證交所太頻繁會暫時擋 IP（DR-083）。 */
	static final java.time.Duration BACKFILL_PAUSE = java.time.Duration.ofSeconds(5);

	/** 每天收盤價最晚 14:10 抓（DR-070）：平日這個時間以後，今天就該有收盤價。 */
	private static final java.time.LocalTime CLOSE_FETCH_TIME = java.time.LocalTime.of(14, 10);

	/** 最近一個應該有收盤價的平日：平日 14:10 以後是今天，否則是前一個平日（DR-083）。不認得國定假日，假日查不到會略過。 */
	static LocalDate lastExpectedCloseDay(LocalDateTime now) {
		LocalDate day = now.toLocalDate();
		if (isWeekday(day) && !now.toLocalTime().isBefore(CLOSE_FETCH_TIME)) {
			return day;
		}
		day = day.minusDays(1);
		while (!isWeekday(day)) {
			day = day.minusDays(1);
		}
		return day;
	}

	private static boolean isWeekday(LocalDate day) {
		return day.getDayOfWeek() != java.time.DayOfWeek.SATURDAY && day.getDayOfWeek() != java.time.DayOfWeek.SUNDAY;
	}

	/**
	 * 開機補抓漏掉的收盤價（spec 7.1-2、DR-083）：上市、上櫃分開看，最新收盤日早於最近一個應該有收盤價的平日，
	 * 就從隔天起用「每日收盤行情」帶日期一天一天補，只補平日、最多往回 {@value #BACKFILL_MAX_DAYS} 天。
	 * 假日查不到略過、不留紀錄；網路或格式錯誤記一筆失敗紀錄，那一邊就不往下查（不重試，等下次啟動或排程）。
	 * 一筆收盤價都沒有的那一邊不補（新安裝由 {@link #onStartup} 的全部抓一次處理）。
	 *
	 * @param pause 每次查詢之間至少間隔多久（測試傳 0）
	 * @return 補到收盤價的天數（兩邊加總）
	 */
	public int backfillMissing(java.time.Duration pause) {
		LocalDate target = lastExpectedCloseDay(LocalDateTime.now(clock));
		boolean[] requested = { false };
		int days = backfillMarket(StockMarket.TWSE, PriceUpdateLog.PRICES, target, pause, requested,
				date -> TwseParser.parseDailyQuotesOn(twse.dailyQuotesJson(date)));
		days += backfillMarket(StockMarket.TPEX, PriceUpdateLog.TPEX_PRICES, target, pause, requested,
				date -> TwseParser.parseTpexDailyQuotes(twse.tpexDailyQuotesJson(date)));
		return days;
	}

	private int backfillMarket(StockMarket market, String kind, LocalDate target, java.time.Duration pause,
			boolean[] requested, java.util.function.Function<LocalDate, List<TwseParser.DailyQuote>> fetch) {
		Optional<LocalDate> latest = prices.findLatestTradeDateOf(market);
		if (latest.isEmpty() || !latest.get().isBefore(target)) {
			return 0;
		}
		LocalDate earliest = target.minusDays(BACKFILL_MAX_DAYS);
		LocalDate day = latest.get().plusDays(1);
		if (day.isBefore(earliest)) {
			day = earliest;
		}
		int days = 0;
		for (; !day.isAfter(target); day = day.plusDays(1)) {
			if (!isWeekday(day)) {
				continue;
			}
			if (requested[0] && !sleep(pause)) {
				return days;
			}
			requested[0] = true;
			List<TwseParser.DailyQuote> quotes;
			try {
				quotes = fetch.apply(day);
			}
			catch (RuntimeException ex) {
				fail(kind, LocalDateTime.now(clock), ex);
				return days;
			}
			if (quotes.isEmpty()) {
				continue;
			}
			refreshQuotes(market, kind, () -> quotes);
			days++;
		}
		return days;
	}

	/** 等一下再查下一天；被中斷（關機）就不再查。 */
	private static boolean sleep(java.time.Duration pause) {
		if (pause.isZero()) {
			return true;
		}
		try {
			Thread.sleep(pause);
			return true;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	/** 只在週一到週五 14:10 抓一次（DR-070，取代 DR-011 的 18:30、21:30）；平日遇到國定假日抓到的是上一個交易日，已經有就不寫。 */
	@Scheduled(cron = "0 10 14 * * MON-FRI", zone = "Asia/Taipei")
	public void scheduled() {
		if (enabled) {
			refreshAll();
			refreshSplits();
			refreshTpexSplits();
		}
	}

	/** 15:00 補抓（DR-071）：14:10 沒拿到今天收盤價（失敗或還沒公布）的那一邊再抓一次。 */
	@Scheduled(cron = "0 0 15 * * MON-FRI", zone = "Asia/Taipei")
	public void retry() {
		if (enabled) {
			retryMissing();
		}
	}

	/**
	 * 上市、上櫃分開判斷：那一邊還沒有今天的收盤價才重抓；除權息只在最近一次抓取不是成功時重抓。
	 * 已經拿到的不重抓，所以一天最多多抓一次；平日國定假日兩邊都沒有新資料，不會寫入。
	 */
	public void retryMissing() {
		LocalDate today = LocalDate.now(clock);
		if (!hasPriceOn(StockMarket.TWSE, today)) {
			refreshPrices();
		}
		if (lastNotOk(PriceUpdateLog.DIVIDENDS)) {
			refreshDividends();
		}
		if (!hasPriceOn(StockMarket.TPEX, today)) {
			refreshTpexPrices();
		}
		if (lastNotOk(PriceUpdateLog.TPEX_DIVIDENDS)) {
			refreshTpexDividends();
		}
		if (lastNotOk(PriceUpdateLog.SPLITS)) {
			refreshSplits();
		}
		if (lastNotOk(PriceUpdateLog.TPEX_SPLITS)) {
			refreshTpexSplits();
		}
	}

	/** 往前抓幾天的恢復買賣參考價表、面額變更預告表（電腦沒開的日子也補得到）。 */
	private static final int SPLIT_LOOKBACK_DAYS = 30;

	/** 面額變更預告表往後抓幾天（停止買賣日在這之內的）。 */
	private static final int SPLIT_LOOKAHEAD_DAYS = 60;

	/**
	 * 證交所的分割與面額變更公告（spec 7.1-7、DR-072）：ETF 分割預告表、ETF 分割恢復買賣參考價、一般股票面額變更預告表。
	 * 三份一起成功才寫（同一個交易）；紀錄種類 SPLITS。回傳新增或更新的筆數。
	 */
	public int refreshSplits() {
		LocalDate today = LocalDate.now(clock);
		LocalDate from = today.minusDays(SPLIT_LOOKBACK_DAYS);
		return refreshSplitNotices(PriceUpdateLog.SPLITS, () -> List.of(
				new SourcedNotices(StockSplitAnnouncement.SOURCE_TWSE_ETF,
						TwseParser.parseTwseEtfSplitNotices(twse.twseEtfSplitNoticesJson())),
				new SourcedNotices(StockSplitAnnouncement.SOURCE_TWSE_PAR, TwseParser.parseTwseParChangeNotices(
						twse.twseParChangeNoticesJson(from, today.plusDays(SPLIT_LOOKAHEAD_DAYS)))),
				new SourcedNotices(StockSplitAnnouncement.SOURCE_TWSE_ETF,
						TwseParser.parseTwseEtfSplitResults(twse.twseEtfSplitResultsJson(from, today)))));
	}

	/** 櫃買中心的 ETF 分割公告（預告表、恢復買賣參考價）：規則同 {@link #refreshSplits()}，紀錄種類 TPEX_SPLITS。 */
	public int refreshTpexSplits() {
		LocalDate today = LocalDate.now(clock);
		return refreshSplitNotices(PriceUpdateLog.TPEX_SPLITS, () -> List.of(
				new SourcedNotices(StockSplitAnnouncement.SOURCE_TPEX_ETF,
						TwseParser.parseTpexEtfSplitNotices(twse.tpexEtfSplitNoticesJson())),
				new SourcedNotices(StockSplitAnnouncement.SOURCE_TPEX_ETF, TwseParser.parseTpexEtfSplitResults(
						twse.tpexEtfSplitResultsJson(today.minusDays(SPLIT_LOOKBACK_DAYS), today)))));
	}

	private record SourcedNotices(String source, List<TwseParser.SplitNotice> notices) {
	}

	/**
	 * 合併規則：同一檔同一個恢復買賣日只存一筆；比例以公告上的數字（預告表）優先，已經存了用價格算的、這次拿到預告表就改成預告表的；
	 * 已經是預告表的不動。代號不在股票清單（還沒抓到的新商品）就略過那一筆。
	 */
	private int refreshSplitNotices(String kind, Supplier<List<SourcedNotices>> fetch) {
		LocalDateTime now = LocalDateTime.now(clock);
		List<SourcedNotices> fetched;
		try {
			fetched = fetch.get();
		}
		catch (RuntimeException ex) {
			return fail(kind, now, ex);
		}
		try {
			Integer written = transaction.execute(status -> {
				int count = 0;
				// 公告上的比例先處理，用價格算的後處理
				for (boolean computed : new boolean[] { false, true }) {
					for (SourcedNotices group : fetched) {
						for (TwseParser.SplitNotice n : group.notices()) {
							if (n.ratioFromPrices() == computed && saveSplit(n, group.source(), now)) {
								count++;
							}
						}
					}
				}
				logs.save(PriceUpdateLog.of(now, kind, null, count, OK));
				return count;
			});
			return written == null ? 0 : written;
		}
		catch (RuntimeException ex) {
			return fail(kind, now, ex);
		}
	}

	private boolean saveSplit(TwseParser.SplitNotice n, String source, LocalDateTime now) {
		Optional<Stock> stock = stocks.findByCode(n.code());
		if (stock.isEmpty()) {
			log.info("分割公告的代號 {} 不在股票清單，略過", n.code());
			return false;
		}
		Long stockId = stock.get().getId();
		Optional<StockSplitAnnouncement> existing = splitAnnouncements.findByStockIdAndResumeDate(stockId,
				n.resumeDate());
		if (existing.isEmpty()) {
			splitAnnouncements.save(StockSplitAnnouncement.of(stockId, n.haltDate(), n.resumeDate(), n.kind(),
					n.ratio(), n.ratioFromPrices(), source, now));
			return true;
		}
		if (existing.get().isRatioFromPrices() && !n.ratioFromPrices()) {
			existing.get().replaceComputed(n.haltDate(), n.kind(), n.ratio(), source, now);
			return true;
		}
		return false;
	}

	private boolean hasPriceOn(StockMarket market, LocalDate day) {
		return prices.findLatestTradeDateOf(market).filter(d -> !d.isBefore(day)).isPresent();
	}

	private boolean lastNotOk(String kind) {
		return logs.findFirstByKindOrderByRunAtDescIdDesc(kind).map(l -> !OK.equals(l.getResult())).orElse(true);
	}

	/** 證交所和櫃買中心依序抓；各自寫紀錄，一邊失敗不影響另一邊（DR-049）。 */
	public void refreshAll() {
		refreshPrices();
		refreshDividends();
		refreshTpexPrices();
		refreshTpexDividends();
	}

	/** 上市股票清單與收盤價：新股票新增、改名更新；同一檔同一天已經有收盤價就不寫。回傳新寫入的收盤價筆數。 */
	public int refreshPrices() {
		return refreshQuotes(StockMarket.TWSE, PriceUpdateLog.PRICES,
				() -> TwseParser.parseDailyQuotes(twse.dailyQuotesJson()));
	}

	/** 上櫃股票清單與收盤價（櫃買中心，DR-049）：規則同 {@link #refreshPrices()}，紀錄種類 TPEX_PRICES。 */
	public int refreshTpexPrices() {
		return refreshQuotes(StockMarket.TPEX, PriceUpdateLog.TPEX_PRICES,
				() -> TwseParser.parseTpexDailyQuotes(twse.tpexDailyQuotesJson()));
	}

	/** 上櫃除權除息預告（櫃買中心，DR-049）：規則同 {@link #refreshDividends()}，紀錄種類 TPEX_DIVIDENDS。 */
	public int refreshTpexDividends() {
		return refreshNotices(StockMarket.TPEX, PriceUpdateLog.TPEX_DIVIDENDS,
				() -> TwseParser.parseTpexDividendNotices(twse.tpexDividendNoticesJson()));
	}

	private int refreshQuotes(StockMarket market, String kind, Supplier<List<TwseParser.DailyQuote>> fetch) {
		LocalDateTime now = LocalDateTime.now(clock);
		List<TwseParser.DailyQuote> quotes;
		try {
			quotes = fetch.get();
		}
		catch (RuntimeException ex) {
			return fail(kind, now, ex);
		}
		// 寫入資料庫也可能失敗（例如資料格式超出欄位），一樣記一筆失敗紀錄，不讓啟動或排程中斷
		try {
			Integer written = transaction.execute(status -> {
				Map<String, Stock> byCode = upsertStocks(quotes, market, now);
				Map<LocalDate, Set<Long>> existing = new HashMap<>();
				int count = 0;
				for (TwseParser.DailyQuote q : quotes) {
					if (q.close() == null || q.close().signum() <= 0) {
						continue;
					}
					Long stockId = byCode.get(q.code()).getId();
					Set<Long> have = existing.computeIfAbsent(q.date(),
							d -> new HashSet<>(prices.findStockIdsByTradeDate(d)));
					if (have.add(stockId)) {
						prices.save(StockPrice.of(stockId, q.date(), q.close()));
						count++;
					}
				}
				LocalDate dataDate = quotes.stream().map(TwseParser.DailyQuote::date).max(LocalDate::compareTo).orElse(null);
				logs.save(PriceUpdateLog.of(now, kind, dataDate, count, OK));
				return count;
			});
			return written == null ? 0 : written;
		}
		catch (RuntimeException ex) {
			return fail(kind, now, ex);
		}
	}

	/** 除權除息預告：依（股票、除權息日）新增或補上金額。回傳處理的筆數。 */
	public int refreshDividends() {
		return refreshNotices(StockMarket.TWSE, PriceUpdateLog.DIVIDENDS,
				() -> TwseParser.parseDividendNotices(twse.dividendNoticesJson()));
	}

	private int refreshNotices(StockMarket market, String kind, Supplier<List<TwseParser.DividendNotice>> fetch) {
		LocalDateTime now = LocalDateTime.now(clock);
		List<TwseParser.DividendNotice> notices;
		try {
			notices = fetch.get();
		}
		catch (RuntimeException ex) {
			return fail(kind, now, ex);
		}
		// 寫入資料庫也可能失敗（例如資料格式超出欄位），一樣記一筆失敗紀錄，不讓啟動或排程中斷
		try {
			Integer written = transaction.execute(status -> {
				Map<String, Stock> byCode = new HashMap<>();
				stocks.findAll().forEach(s -> byCode.put(s.getCode(), s));
				for (TwseParser.DividendNotice n : notices) {
					Stock stock = byCode.computeIfAbsent(n.code(),
							code -> stocks.save(Stock.create(code, n.name(), market, now)));
					dividends.findByStockIdAndExDate(stock.getId(), n.exDate())
						.ifPresentOrElse(d -> d.update(n.cashPerShare(), n.stockRatio(), now),
								() -> dividends.save(Dividend.of(stock.getId(), n.exDate(), n.cashPerShare(),
										n.stockRatio(), now)));
				}
				logs.save(PriceUpdateLog.of(now, kind, null, notices.size(), OK));
				return notices.size();
			});
			return written == null ? 0 : written;
		}
		catch (RuntimeException ex) {
			return fail(kind, now, ex);
		}
	}

	/**
	 * 某檔股票某天的收盤價：先查本機；沒有就抓那個月、把當月每天都存起來（已有的不覆蓋）。
	 * 那天沒資料（假日）或抓不到都回空，抓不到會寫失敗紀錄。
	 * 不加 @Transactional：網路請求不放在資料庫交易裡；寫入與紀錄各用獨立的新交易（REQUIRES_NEW），
	 * 失敗不會讓呼叫端的交易變成只能 rollback。
	 */
	public Optional<BigDecimal> closeOn(String stockCode, LocalDate date) {
		return closeOn(stockCode, date, new HashSet<>());
	}

	/**
	 * 同上，但呼叫端一次要查很多天時傳同一個 fetchedMonths（「代號|年月」）：這個月已經抓過了，
	 * 本機又沒有那天的價格（假日或沒資料），就不再重抓，直接回空。
	 */
	public Optional<BigDecimal> closeOn(String stockCode, LocalDate date, Set<String> fetchedMonths) {
		Optional<Stock> stock = stocks.findByCode(stockCode);
		if (stock.isEmpty()) {
			return Optional.empty();
		}
		Long stockId = stock.get().getId();
		Optional<StockPrice> stored = prices.findByStockIdAndTradeDate(stockId, date);
		if (stored.isPresent()) {
			return Optional.of(stored.get().getClosePrice());
		}
		if (!fetchedMonths.add(stockCode + "|" + YearMonth.from(date))) {
			return Optional.empty();
		}
		LocalDateTime now = LocalDateTime.now(clock);
		List<TwseParser.DailyQuote> quotes;
		try {
			// 上櫃股票向櫃買中心抓（DR-049），上市向證交所 STOCK_DAY（DR-052）
			quotes = stock.get().getMarket() == StockMarket.TPEX
					? TwseParser.parseTpexMonthlyQuotes(stockCode, twse.tpexMonthlyQuotesJson(stockCode, YearMonth.from(date)))
					: TwseParser.parseMonthlyQuotes(stockCode, twse.monthlyQuotesJson(stockCode, YearMonth.from(date)));
		}
		catch (RuntimeException ex) {
			historyLog(now, date, 0, ex);
			return Optional.empty();
		}
		BigDecimal found = quotes.stream()
			.filter(q -> q.date().equals(date) && q.close().signum() > 0)
			.map(TwseParser.DailyQuote::close)
			.findFirst()
			.orElse(null);
		try {
			Integer count = newTransaction.execute(status -> {
				int saved = 0;
				for (TwseParser.DailyQuote q : quotes) {
					if (q.close().signum() > 0 && prices.findByStockIdAndTradeDate(stockId, q.date()).isEmpty()) {
						prices.save(StockPrice.of(stockId, q.date(), q.close()));
						saved++;
					}
				}
				return saved;
			});
			newTransaction.executeWithoutResult(status -> logs.save(PriceUpdateLog.of(now, PriceUpdateLog.HISTORY, date,
					count == null ? 0 : count, OK)));
		}
		catch (RuntimeException ex) {
			// 存不進去（例如和排程同時寫入）：抓到的價格仍然可用，只記失敗紀錄
			historyLog(now, date, 0, ex);
		}
		return Optional.ofNullable(found);
	}

	/**
	 * 某檔股票某個月每天的收盤價（報酬計算機找第一個交易日，DR-102）：一定向官方抓（本機可能只有其中幾天），
	 * 存進 stock_price（已有的不覆蓋），回傳收盤價大於 0 的日子、日期由小到大；那個月沒有成交回空。
	 * 抓不到丟 {@link MarketDataUnavailableException}，讓呼叫端顯示「稍後再試」，不當成沒有資料。
	 */
	public List<TwseParser.DailyQuote> monthCloses(String stockCode, YearMonth month) {
		Stock stock = stocks.findByCode(stockCode)
			.orElseThrow(() -> new IllegalArgumentException("股票清單裡沒有 " + stockCode));
		Long stockId = stock.getId();
		List<TwseParser.DailyQuote> quotes;
		try {
			quotes = stock.getMarket() == StockMarket.TPEX
					? TwseParser.parseTpexMonthlyQuotes(stockCode, twse.tpexMonthlyQuotesJson(stockCode, month))
					: TwseParser.parseMonthlyQuotes(stockCode, twse.monthlyQuotesJson(stockCode, month));
		}
		catch (RuntimeException ex) {
			historyLog(LocalDateTime.now(clock), month.atDay(1), 0, ex);
			throw new MarketDataUnavailableException("抓不到 " + stockCode + " " + month + " 的收盤價", ex);
		}
		List<TwseParser.DailyQuote> valid = quotes.stream()
			.filter(q -> q.close().signum() > 0)
			.sorted(java.util.Comparator.comparing(TwseParser.DailyQuote::date))
			.toList();
		try {
			newTransaction.executeWithoutResult(status -> {
				for (TwseParser.DailyQuote q : valid) {
					if (prices.findByStockIdAndTradeDate(stockId, q.date()).isEmpty()) {
						prices.save(StockPrice.of(stockId, q.date(), q.close()));
					}
				}
			});
		}
		catch (RuntimeException ex) {
			// 存不進去（例如和排程同時寫入）：抓到的價格仍然可用
			log.warn("{} {} 的收盤價存不進去", stockCode, month, ex);
		}
		return valid;
	}

	/**
	 * 證交所每日收盤行情某一天的全部上市收盤價（上市 ETF 2010 年以前的起點，DR-104；最早 2004-02-11）。
	 * 休市（「很抱歉，沒有符合條件的資料!」）回空；抓不到丟 {@link MarketDataUnavailableException}。不存進資料庫。
	 */
	public Optional<List<TwseParser.DailyQuote>> dayQuotes(LocalDate date) {
		List<TwseParser.DailyQuote> quotes;
		try {
			quotes = TwseParser.parseDailyQuotesOn(twse.dailyQuotesJson(date));
		}
		catch (RuntimeException ex) {
			historyLog(LocalDateTime.now(clock), date, 0, ex);
			throw new MarketDataUnavailableException("抓不到 " + date + " 的每日收盤行情", ex);
		}
		return quotes.isEmpty() ? Optional.empty() : Optional.of(quotes);
	}

	/** 本機已有的某天收盤價；沒有就回空，不向官方請求。 */
	public Optional<BigDecimal> storedClose(String stockCode, LocalDate date) {
		return stocks.findByCode(stockCode)
			.flatMap(s -> prices.findByStockIdAndTradeDate(s.getId(), date))
			.map(StockPrice::getClosePrice);
	}

	/** 存一筆收盤價（已有的不覆蓋）；存不進去只記 log，抓到的價格仍然可用。 */
	public void storeClose(String stockCode, TwseParser.DailyQuote quote) {
		if (quote.close().signum() <= 0) {
			return;
		}
		try {
			newTransaction.executeWithoutResult(status -> stocks.findByCode(stockCode).ifPresent(s -> {
				if (prices.findByStockIdAndTradeDate(s.getId(), quote.date()).isEmpty()) {
					prices.save(StockPrice.of(s.getId(), quote.date(), quote.close()));
				}
			}));
		}
		catch (RuntimeException ex) {
			log.warn("{} {} 的收盤價存不進去", stockCode, quote.date(), ex);
		}
	}

	private void historyLog(LocalDateTime now, LocalDate date, int count, RuntimeException ex) {
		log.warn("歷史收盤價抓取失敗：{}", date, ex);
		String reason = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
		try {
			newTransaction.executeWithoutResult(
					status -> logs.save(PriceUpdateLog.of(now, PriceUpdateLog.HISTORY, date, count, "失敗：" + reason)));
		}
		catch (RuntimeException logEx) {
			log.warn("歷史收盤價失敗紀錄也寫不進去", logEx);
		}
	}

	/** 最新一筆收盤價的日期（畫面顯示「股價更新至」）。 */
	@Transactional(readOnly = true)
	public Optional<LocalDate> latestPriceDate() {
		return prices.findLatestTradeDate();
	}

	/**
	 * 新股票照來源市場建立；已經有的照樣改名。代號已經是另一個市場的（理論上不會發生）：不改市場、不改名，記一筆警告（DR-049）。
	 */
	private Map<String, Stock> upsertStocks(List<TwseParser.DailyQuote> quotes, StockMarket market, LocalDateTime now) {
		Map<String, Stock> byCode = new HashMap<>();
		stocks.findAll().forEach(s -> byCode.put(s.getCode(), s));
		for (TwseParser.DailyQuote q : quotes) {
			Stock existing = byCode.get(q.code());
			if (existing == null) {
				byCode.put(q.code(), stocks.save(Stock.create(q.code(), q.name(), market, now)));
			}
			else if (existing.getMarket() != market) {
				log.warn("代號 {} 已經是{}股票，{}資料裡又出現，不覆蓋", q.code(), existing.getMarket().label(), market.label());
			}
			else {
				existing.rename(q.name(), now);
			}
		}
		return byCode;
	}

	private int fail(String kind, LocalDateTime now, RuntimeException ex) {
		log.warn("股價資料 {} 抓取失敗，下次排程再試", kind, ex);
		transaction.executeWithoutResult(
				status -> logs.save(PriceUpdateLog.of(now, kind, null, 0, "失敗：" + ex.getMessage())));
		return 0;
	}

}
