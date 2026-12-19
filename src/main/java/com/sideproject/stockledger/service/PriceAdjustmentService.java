package com.sideproject.stockledger.service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.sideproject.stockledger.dto.AdjustmentProgress;
import com.sideproject.stockledger.entity.AdjustmentSource;
import com.sideproject.stockledger.entity.PriceAdjustmentEvent;
import com.sideproject.stockledger.entity.PriceAdjustmentFetch;
import com.sideproject.stockledger.entity.PriceUpdateLog;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.repository.PriceAdjustmentEventRepository;
import com.sideproject.stockledger.repository.PriceAdjustmentFetchRepository;
import com.sideproject.stockledger.repository.PriceUpdateLogRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.service.PriceAdjustmentParser.Row;

/**
 * 報酬計算機的歷史價格調整事件（spec 5.7、7.1-8，DR-101、DR-102）：從證交所、櫃買中心的官方表抓「前收盤、參考價」。
 *
 * <p>還沒準備好時啟動就在背景補，之後每個平日 14:30（14:10 收盤價、14:20 配息之後）補最近 40 天。
 * 除權息表很慢，一年一年抓，每抓完一年記在 price_adjustment_fetch，關機後下次只補沒完成的年份；其他小表一次抓全部。
 * 全部是共用資料；只存股票清單裡有的代號。網路請求不放在資料庫交易裡，一個來源（或一年）失敗不影響其他。
 */
@Service
public class PriceAdjustmentService {

	private static final Logger log = LoggerFactory.getLogger(PriceAdjustmentService.class);

	/** 之後每次往回重抓幾天（電腦沒開的日子、官方晚公布的也補得到）。 */
	static final int LOOKBACK_DAYS = 40;

	/** 抓到這幾天內就算準備好（不認得國定假日，連假也不會誤判）。 */
	static final int READY_WITHIN_DAYS = 7;

	private static final String OK = "OK";

	private final TwseClient twse;
	private final StockRepository stocks;
	private final PriceAdjustmentEventRepository events;
	private final PriceAdjustmentFetchRepository fetches;
	private final PriceUpdateLogRepository logs;
	private final TransactionTemplate transaction;
	private final Clock clock;
	private final boolean enabled;
	private final Duration pause;
	private final AtomicBoolean running = new AtomicBoolean();
	private final FirstTradeService firstTrade;

	public PriceAdjustmentService(TwseClient twse, StockRepository stocks, PriceAdjustmentEventRepository events,
			PriceAdjustmentFetchRepository fetches, PriceUpdateLogRepository logs, TransactionTemplate transaction,
			Clock clock, @Value("${app.market.enabled:true}") boolean enabled,
			@Value("${app.market.request-pause:PT5S}") Duration pause, FirstTradeService firstTrade) {
		this.firstTrade = firstTrade;
		this.twse = twse;
		this.stocks = stocks;
		this.events = events;
		this.fetches = fetches;
		this.logs = logs;
		this.transaction = transaction;
		this.clock = clock;
		this.enabled = enabled;
		this.pause = pause;
	}

	/**
	 * 還沒準備好（新安裝、剛升級或上次沒抓完）：啟動後在背景補，不拖慢啟動。
	 * 排在 MarketDataService 之後：新安裝時它會先把股票清單抓好（同步），這裡才知道要存哪些代號。
	 */
	@EventListener(ApplicationReadyEvent.class)
	@Order(Ordered.LOWEST_PRECEDENCE)
	public void onStartup() {
		if (enabled && !progress().ready()) {
			Thread.ofVirtual().name("price-adjustment-backfill").start(() -> {
				try {
					int saved = refresh();
					log.info("price-adjustment-backfill 完成，新增 {} 筆", saved);
				}
				catch (RuntimeException ex) {
					log.warn("price-adjustment-backfill 失敗", ex);
				}
			});
		}
	}

	@Scheduled(cron = "0 30 14 * * MON-FRI", zone = "Asia/Taipei")
	public void scheduled() {
		if (enabled) {
			refresh();
		}
	}

	/** 每個來源補到今天；回傳新增的筆數。已經有人在跑就直接回 0。 */
	public int refresh() {
		if (!running.compareAndSet(false, true)) {
			return 0;
		}
		try {
			LocalDate today = LocalDate.now(clock);
			Map<String, Stock> byCode = new HashMap<>();
			stocks.findAll().forEach(s -> byCode.put(s.getCode(), s));
			if (byCode.isEmpty()) {
				// 新安裝時清單還沒抓到（或抓失敗）：這時記進度，那些年份就永遠是空的；等清單有了（最晚平日 14:30）再補
				log.info("股票清單是空的，先不準備價格調整事件");
				return 0;
			}
			int saved = 0;
			boolean first = true;
			for (AdjustmentSource source : AdjustmentSource.values()) {
				LocalDateTime now = LocalDateTime.now(clock);
				int sourceSaved = 0;
				boolean failed = false;
				for (Range range : ranges(source, today)) {
					if (!first) {
						sleep();
					}
					first = false;
					try {
						List<Row> rows = PriceAdjustmentParser.parse(source, fetch(source, range.from(), range.to()));
						Integer count = transaction.execute(status -> store(source, range, rows, byCode, now));
						sourceSaved += count == null ? 0 : count;
					}
					catch (RuntimeException ex) {
						failed = true;
						fail(source, range, now, ex);
					}
				}
				if (!failed) {
					int count = sourceSaved;
					transaction.executeWithoutResult(
							status -> logs.save(PriceUpdateLog.of(now, logKind(source), today, count, OK)));
				}
				saved += sourceSaved;
			}
			prepareEarlyEtfs();
			return saved;
		}
		finally {
			running.set(false);
		}
	}

	/**
	 * 補完歷史之後（成功或部分失敗都一樣）：上市 ETF 2010 年以前的起點先找好（DR-104），報酬計算機就不用等。
	 * 和補歷史同一個執行緒、同一個「同時只跑一個」的鎖；失敗只記 log。
	 */
	private void prepareEarlyEtfs() {
		try {
			sleep();
			int found = firstTrade.prepareEarlyTwseEtfs();
			if (found > 0) {
				log.info("上市 ETF 2010 年以前的起點，這次找好 {} 檔", found);
			}
		}
		catch (RuntimeException ex) {
			log.warn("上市 ETF 2010 年以前的起點準備失敗", ex);
		}
	}

	/** 每個來源都抓到最近，而且除權息表每一年都抓完（過去的年份抓到 12/31），才算準備好。 */
	public AdjustmentProgress progress() {
		LocalDate today = LocalDate.now(clock);
		LocalDate recent = today.minusDays(READY_WITHIN_DAYS);
		boolean ready = true;
		int done = 0;
		int total = 0;
		for (AdjustmentSource source : AdjustmentSource.values()) {
			List<PriceAdjustmentFetch> records = fetches.findBySource(source);
			Optional<LocalDate> latest = records.stream().map(PriceAdjustmentFetch::getFetchedThrough).max(LocalDate::compareTo);
			if (latest.isEmpty() || latest.get().isBefore(recent)) {
				ready = false;
			}
			if (source.yearly()) {
				for (int year = source.firstDate().getYear(); year <= today.getYear(); year++) {
					total++;
					LocalDate needed = year == today.getYear() ? recent : LocalDate.of(year, 12, 31);
					int y = year;
					if (records.stream().anyMatch(r -> r.getYear() == y && !r.getFetchedThrough().isBefore(needed))) {
						done++;
					}
				}
			}
		}
		// 有一年沒抓完（例如逾時）也還沒準備好：不然那年的配息會漏算，報酬率偏低卻看不出來
		return new AdjustmentProgress(ready && done == total, running.get(), done, total);
	}

	/** 一次請求的範圍；year 是記在 price_adjustment_fetch 的那一年。 */
	private record Range(int year, LocalDate from, LocalDate to) {
	}

	/**
	 * 一年一年的表：從資料起點那年到今年，抓完 12/31 的年份跳過，其他從「抓到哪天 − 40 天」（沒抓過就從年初）抓到年底或今天。
	 * 其他表：沒抓過就從資料起點一次抓到今天，之後從「最近抓到哪天 − 40 天」抓到今天，記在今年。
	 */
	private List<Range> ranges(AdjustmentSource source, LocalDate today) {
		List<PriceAdjustmentFetch> records = fetches.findBySource(source);
		if (!source.yearly()) {
			LocalDate from = records.stream()
				.map(PriceAdjustmentFetch::getFetchedThrough)
				.max(LocalDate::compareTo)
				.map(d -> max(d.minusDays(LOOKBACK_DAYS), source.firstDate()))
				.orElse(source.firstDate());
			return List.of(new Range(today.getYear(), from, today));
		}
		Map<Integer, LocalDate> through = new HashMap<>();
		records.forEach(r -> through.put(r.getYear(), r.getFetchedThrough()));
		List<Range> result = new ArrayList<>();
		for (int year = source.firstDate().getYear(); year <= today.getYear(); year++) {
			LocalDate yearEnd = LocalDate.of(year, 12, 31);
			LocalDate fetched = through.get(year);
			if (year < today.getYear() && fetched != null && !fetched.isBefore(yearEnd)) {
				continue;
			}
			LocalDate yearStart = max(LocalDate.of(year, 1, 1), source.firstDate());
			LocalDate from = fetched == null ? yearStart : max(fetched.minusDays(LOOKBACK_DAYS), yearStart);
			result.add(new Range(year, from, min(yearEnd, today)));
		}
		return result;
	}

	private String fetch(AdjustmentSource source, LocalDate from, LocalDate to) {
		return switch (source) {
			case TWSE_EX_RIGHT -> twse.twseDividendHistoryJson(from, to);
			case TPEX_EX_RIGHT -> twse.tpexDividendHistoryJson(from, to);
			case TWSE_ETF_SPLIT -> twse.twseEtfSplitResultsJson(from, to);
			case TPEX_ETF_SPLIT -> twse.tpexEtfSplitResultsJson(from, to);
			case TWSE_PAR -> twse.twseParChangeResultsJson(from, to);
			case TWSE_REDUCTION -> twse.twseReductionResultsJson(from, to);
			case TPEX_REDUCTION -> twse.tpexReductionResultsJson(from, to);
		};
	}

	/** 存清單裡有的、還沒存過的事件，再記這個範圍抓到哪天（同一個交易：事件和進度一起成功或一起失敗）。 */
	private int store(AdjustmentSource source, Range range, List<Row> rows, Map<String, Stock> byCode,
			LocalDateTime now) {
		int count = 0;
		for (Row row : rows) {
			Stock stock = byCode.get(row.code());
			if (stock == null || events.existsByStockIdAndEventDateAndKind(stock.getId(), row.date(), row.kind())) {
				continue;
			}
			events.save(PriceAdjustmentEvent.of(stock.getId(), row.date(), row.kind(), row.preClose(), row.refPrice(),
					source, now));
			count++;
		}
		PriceAdjustmentFetch record = fetches.findBySourceAndYear(source, range.year())
			.orElseGet(() -> PriceAdjustmentFetch.of(source, range.year(), range.to()));
		record.setFetchedThrough(range.to());
		fetches.save(record);
		return count;
	}

	private void fail(AdjustmentSource source, Range range, LocalDateTime now, RuntimeException ex) {
		log.warn("價格調整事件 {} {}～{} 抓取失敗，下次再試", source, range.from(), range.to(), ex);
		transaction.executeWithoutResult(status -> logs.save(PriceUpdateLog.of(now, logKind(source), null, 0,
				"失敗：" + range.from() + "～" + range.to() + " " + ex.getMessage())));
	}

	/** PriceUpdateLog.kind 是 VARCHAR(20)；最長的 ADJ_TWSE_ETF_SPLIT 是 18 字。 */
	private static String logKind(AdjustmentSource source) {
		return "ADJ_" + source.name();
	}

	/** 證交所太頻繁會暫時擋 IP（DR-083），每次請求之間停一下。 */
	private void sleep() {
		if (pause.isZero()) {
			return;
		}
		try {
			Thread.sleep(pause);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("準備歷史資料被中斷", ex);
		}
	}

	private static LocalDate min(LocalDate a, LocalDate b) {
		return a.isBefore(b) ? a : b;
	}

	private static LocalDate max(LocalDate a, LocalDate b) {
		return a.isAfter(b) ? a : b;
	}

}
