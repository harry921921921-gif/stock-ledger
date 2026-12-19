package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.sideproject.stockledger.calculator.DividendScheduleCalculator;
import com.sideproject.stockledger.calculator.DividendScheduleCalculator.ExDividend;
import com.sideproject.stockledger.entity.Dividend;
import com.sideproject.stockledger.entity.PriceUpdateLog;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockKind;
import com.sideproject.stockledger.entity.StockMarket;
import com.sideproject.stockledger.repository.DividendRepository;
import com.sideproject.stockledger.repository.PriceUpdateLogRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.service.DividendScheduleParser.PayDateNotice;

/**
 * 配息資料補齊（DR-093）：每個平日 14:20（收盤價 14:10 抓完、股票清單已更新後）補抓已除息的歷史與發放日。
 * 全部是共用資料（沒有 user_id）；只更新清單裡已經有的股票，不新增股票。各來源分開寫紀錄，一個失敗不影響其他。
 * 網路請求不放在資料庫交易裡。
 */
@Service
public class DividendScheduleService {

	private static final Logger log = LoggerFactory.getLogger(DividendScheduleService.class);

	/** 第一次（還沒成功抓過歷史）往回補幾年。 */
	static final int FIRST_HISTORY_YEARS = 2;

	/** 之後每天往回抓幾天的歷史（電腦沒開的日子也補得到）。 */
	static final int HISTORY_LOOKBACK_DAYS = 40;

	/** 櫃買 ETF 只查最近這麼多天內除息、還沒有發放日的（一檔一次請求，不全部查）。 */
	static final int TPEX_ETF_LOOKBACK_DAYS = 90;

	private static final int ROC_OFFSET = 1911;

	private static final String OK = "OK";

	private final TwseClient twse;
	private final StockRepository stocks;
	private final DividendRepository dividends;
	private final PriceUpdateLogRepository logs;
	private final TransactionTemplate transaction;
	private final Clock clock;
	private final boolean enabled;
	private final Duration pause;

	public DividendScheduleService(TwseClient twse, StockRepository stocks, DividendRepository dividends,
			PriceUpdateLogRepository logs, TransactionTemplate transaction, Clock clock,
			@Value("${app.market.enabled:true}") boolean enabled,
			@Value("${app.market.request-pause:PT5S}") Duration pause) {
		this.twse = twse;
		this.stocks = stocks;
		this.dividends = dividends;
		this.logs = logs;
		this.transaction = transaction;
		this.clock = clock;
		this.enabled = enabled;
		this.pause = pause;
	}

	/** 還沒成功補過歷史（新安裝或剛升級）：啟動後在背景補一次，不拖慢啟動。 */
	@EventListener(ApplicationReadyEvent.class)
	public void onStartup() {
		if (enabled && neverOk(PriceUpdateLog.DIVIDEND_HISTORY)) {
			Thread.ofVirtual().name("dividend-backfill").start(() -> {
				try {
					refreshAll();
				}
				catch (RuntimeException ex) {
					log.warn("開機補抓配息資料失敗", ex);
				}
			});
		}
	}

	@Scheduled(cron = "0 20 14 * * MON-FRI", zone = "Asia/Taipei")
	public void scheduled() {
		if (enabled) {
			refreshAll();
		}
	}

	/** 先補歷史（除息日、金額），再補發放日（要對到除息紀錄）。 */
	public void refreshAll() {
		refreshHistory();
		refreshPayDates();
	}

	// ---------- 已除息的歷史 ----------

	/** 上市、上櫃的除權除息計算結果表：第一次補 2 年（一年一段），之後補最近 40 天。回傳寫入或更新的筆數。 */
	public int refreshHistory() {
		LocalDate today = LocalDate.now(clock);
		LocalDate from = neverOk(PriceUpdateLog.DIVIDEND_HISTORY) ? today.minusYears(FIRST_HISTORY_YEARS)
				: today.minusDays(HISTORY_LOOKBACK_DAYS);
		List<Supplier<List<TwseParser.DividendNotice>>> fetches = new ArrayList<>();
		for (LocalDate start = from; !start.isAfter(today); start = start.plusYears(1)) {
			LocalDate s = start;
			LocalDate e = min(start.plusYears(1).minusDays(1), today);
			fetches.add(() -> DividendScheduleParser.parseTwseHistory(twse.twseDividendHistoryJson(s, e)));
			fetches.add(() -> DividendScheduleParser.parseTpexHistory(twse.tpexDividendHistoryJson(s, e)));
		}
		LocalDateTime now = LocalDateTime.now(clock);
		List<TwseParser.DividendNotice> notices = new ArrayList<>();
		try {
			for (int i = 0; i < fetches.size(); i++) {
				if (i > 0) {
					sleep();
				}
				notices.addAll(fetches.get(i).get());
			}
		}
		catch (RuntimeException ex) {
			return fail(PriceUpdateLog.DIVIDEND_HISTORY, now, ex);
		}
		try {
			Integer written = transaction.execute(status -> {
				Map<String, Stock> byCode = stocksByCode();
				int count = 0;
				for (TwseParser.DividendNotice n : notices) {
					Stock stock = byCode.get(n.code());
					if (stock == null) {
						continue;
					}
					dividends.findByStockIdAndExDate(stock.getId(), n.exDate())
						.ifPresentOrElse(d -> d.update(n.cashPerShare(), null, now),
								() -> dividends.save(Dividend.of(stock.getId(), n.exDate(), n.cashPerShare(), null, now)));
					count++;
				}
				logs.save(PriceUpdateLog.of(now, PriceUpdateLog.DIVIDEND_HISTORY, today, count, OK));
				return count;
			});
			return written == null ? 0 : written;
		}
		catch (RuntimeException ex) {
			return fail(PriceUpdateLog.DIVIDEND_HISTORY, now, ex);
		}
	}

	// ---------- 發放日 ----------

	/**
	 * 股票用公開資訊觀測站（上市、上櫃，今年與去年的公告），上市 ETF 用證交所 ETF e添富（今年與去年），
	 * 上櫃 ETF 用櫃買 ETF 訊息中心（只查最近 90 天內除息、還沒有發放日的）。回傳補上或改了發放日的筆數。
	 */
	public int refreshPayDates() {
		LocalDate today = LocalDate.now(clock);
		int year = today.getYear();
		LocalDateTime now = LocalDateTime.now(clock);
		List<PayDateNotice> notices = new ArrayList<>();
		// 普通股每股面額（DR-097）：同一張表，去年的先放、今年的蓋過去
		Map<String, BigDecimal> parValues = new LinkedHashMap<>();
		try {
			for (int y : new int[] { year - 1, year }) {
				for (StockMarket market : new StockMarket[] { StockMarket.TWSE, StockMarket.TPEX }) {
					String html = twse.mopsPayDatesHtml(market, y - ROC_OFFSET);
					notices.addAll(DividendScheduleParser.parseMopsPayDates(html));
					parValues.putAll(DividendScheduleParser.parseMopsParValues(html));
					sleep();
				}
				notices.addAll(DividendScheduleParser.parseTwseEtfPayDates(twse.twseEtfPayDatesHtml(y)));
				sleep();
			}
			for (String code : tpexEtfsToCheck(today)) {
				notices.addAll(DividendScheduleParser.parseTpexEtfPayDates(code, twse.tpexEtfProductJson(code)));
				sleep();
			}
		}
		catch (RuntimeException ex) {
			return fail(PriceUpdateLog.PAY_DATES, now, ex);
		}
		try {
			Integer written = transaction.execute(status -> {
				int count = applyPayDates(notices, now);
				applyParValues(parValues, now);
				logs.save(PriceUpdateLog.of(now, PriceUpdateLog.PAY_DATES, today, count, OK));
				return count;
			});
			return written == null ? 0 : written;
		}
		catch (RuntimeException ex) {
			return fail(PriceUpdateLog.PAY_DATES, now, ex);
		}
	}

	/**
	 * 有除息日的：對到同一檔同一天的除息紀錄（沒有就新增一筆，金額照公告）；
	 * 沒有除息日的（櫃買 ETF）：用金額對到發放日前 60 天內最近的除息，對不到就略過，不推估。
	 */
	private int applyPayDates(List<PayDateNotice> notices, LocalDateTime now) {
		Map<String, Stock> byCode = stocksByCode();
		int count = 0;
		for (PayDateNotice n : notices) {
			Stock stock = byCode.get(n.code());
			if (stock == null) {
				continue;
			}
			LocalDate exDate = n.exDate();
			if (exDate == null) {
				List<ExDividend> known = dividends.findByStockIdInOrderByExDateDesc(Set.of(stock.getId())).stream()
					.map(d -> new ExDividend(d.getExDate(), d.getCashPerShare(), d.getPayDate()))
					.toList();
				exDate = DividendScheduleCalculator.matchByAmount(known, n.payDate(), n.cashPerShare()).orElse(null);
				if (exDate == null) {
					continue;
				}
			}
			LocalDate ex = exDate;
			Dividend d = dividends.findByStockIdAndExDate(stock.getId(), ex).orElse(null);
			if (d == null) {
				if (n.cashPerShare() == null) {
					continue;
				}
				d = dividends.save(Dividend.of(stock.getId(), ex, n.cashPerShare(), null, now));
			}
			if (d.updatePayDate(n.payDate(), now)) {
				count++;
			}
		}
		return count;
	}

	/** 公告的面額和存的不一樣就更新（不算進發放日的筆數）。 */
	private void applyParValues(Map<String, BigDecimal> parValues, LocalDateTime now) {
		Map<String, Stock> byCode = stocksByCode();
		parValues.forEach((code, par) -> {
			Stock stock = byCode.get(code);
			if (stock != null) {
				stock.updateParValue(par, now);
			}
		});
	}

	/** 最近 90 天內（含以後）除息、還沒有發放日的上櫃 ETF 代號。 */
	private Set<String> tpexEtfsToCheck(LocalDate today) {
		Map<Long, Stock> byId = new HashMap<>();
		stocks.findAll().forEach(s -> byId.put(s.getId(), s));
		Set<String> codes = new HashSet<>();
		for (Dividend d : dividends.findByExDateGreaterThanEqual(today.minusDays(TPEX_ETF_LOOKBACK_DAYS))) {
			Stock s = byId.get(d.getStockId());
			if (s != null && s.getMarket() == StockMarket.TPEX && EnumSet.of(StockKind.ETF, StockKind.BOND_ETF).contains(s.getKind())
					&& d.getPayDate() == null && d.getCashPerShare() != null && d.getCashPerShare().signum() > 0) {
				codes.add(s.getCode());
			}
		}
		return codes;
	}

	// ---------- 共用 ----------

	private Map<String, Stock> stocksByCode() {
		Map<String, Stock> byCode = new HashMap<>();
		stocks.findAll().forEach(s -> byCode.put(s.getCode(), s));
		return byCode;
	}

	private boolean neverOk(String kind) {
		return logs.findFirstByKindAndResultOrderByRunAtDescIdDesc(kind, OK).isEmpty();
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
			throw new IllegalStateException("補抓配息資料被中斷", ex);
		}
	}

	private int fail(String kind, LocalDateTime now, RuntimeException ex) {
		log.warn("配息資料 {} 抓取失敗，下次排程再試", kind, ex);
		transaction.executeWithoutResult(
				status -> logs.save(PriceUpdateLog.of(now, kind, null, 0, "失敗：" + ex.getMessage())));
		return 0;
	}

	private static LocalDate min(LocalDate a, LocalDate b) {
		return a.isBefore(b) ? a : b;
	}

}
