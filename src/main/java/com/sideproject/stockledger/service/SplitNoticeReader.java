package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import com.sideproject.stockledger.calculator.EffectiveRateSelector;
import com.sideproject.stockledger.calculator.PriceDropCalculator;
import com.sideproject.stockledger.calculator.RateCandidate;
import com.sideproject.stockledger.calculator.SplitRatioCalculator;
import com.sideproject.stockledger.dto.PageNotice;
import com.sideproject.stockledger.entity.AutoSplitOutcome;
import com.sideproject.stockledger.entity.AutoSplitRecord;
import com.sideproject.stockledger.entity.RateKind;
import com.sideproject.stockledger.entity.SplitKind;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockPrice;
import com.sideproject.stockledger.entity.StockSplitAnnouncement;
import com.sideproject.stockledger.entity.Trade;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.AutoSplitRecordRepository;
import com.sideproject.stockledger.repository.RateSettingRepository;
import com.sideproject.stockledger.repository.SplitAlertDismissalRepository;
import com.sideproject.stockledger.repository.StockPriceRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.repository.StockSplitAnnouncementRepository;
import com.sideproject.stockledger.repository.TradeRepository;

/**
 * 分割的提醒（spec 4.2-9、DR-072），給 {@link NoticeService} 用；只讀 Repository，不依賴任何 Service（避免循環依賴）。
 * <ul>
 * <li>自動記了、或系統記不了要使用者處理的公告：恢復買賣日後 30 天內顯示。</li>
 * <li>跌幅提醒：持股最新收盤比前一個交易日（有收盤價的前一天，連假也對）跌超過門檻（RateSetting SPLIT_ALERT_DROP），
 * 而且附近沒有分割公告、沒有被按「不是分割」、那幾天也沒有記分割。</li>
 * </ul>
 */
@Component
class SplitNoticeReader {

	/** 自動記錄的通知顯示幾天。 */
	private static final int SHOW_DAYS = 30;

	/** 跌幅那天前後幾天有分割公告，就不另外提醒。 */
	private static final int NEARBY_DAYS = 7;

	private final AutoSplitRecordRepository records;
	private final StockSplitAnnouncementRepository announcements;
	private final StockRepository stocks;
	private final StockPriceRepository prices;
	private final TradeRepository trades;
	private final SplitAlertDismissalRepository dismissals;
	private final RateSettingRepository rates;
	private final Clock clock;

	SplitNoticeReader(AutoSplitRecordRepository records, StockSplitAnnouncementRepository announcements,
			StockRepository stocks, StockPriceRepository prices, TradeRepository trades,
			SplitAlertDismissalRepository dismissals, RateSettingRepository rates, Clock clock) {
		this.records = records;
		this.announcements = announcements;
		this.stocks = stocks;
		this.prices = prices;
		this.trades = trades;
		this.dismissals = dismissals;
		this.rates = rates;
		this.clock = clock;
	}

	List<PageNotice> notices(Long userId) {
		List<PageNotice> result = new ArrayList<>();
		addAutoRecords(userId, result);
		addDropAlerts(userId, result);
		return result;
	}

	private void addAutoRecords(Long userId, List<PageNotice> result) {
		LocalDate today = LocalDate.now(clock);
		for (AutoSplitRecord r : records.findByUserIdOrderByIdAsc(userId)) {
			if (r.getOutcome() != AutoSplitOutcome.RECORDED && r.getOutcome() != AutoSplitOutcome.NEEDS_USER) {
				continue;
			}
			StockSplitAnnouncement a = announcements.findById(r.getAnnouncementId()).orElse(null);
			if (a == null || today.isAfter(a.getResumeDate().plusDays(SHOW_DAYS))) {
				continue;
			}
			String code = stocks.findById(a.getStockId()).map(Stock::getCode).orElse("");
			if (r.getOutcome() == AutoSplitOutcome.RECORDED) {
				String what = a.getKind() == SplitKind.REVERSE_SPLIT
						? " " + SplitRatioCalculator.reverseWhole(a.getRatio()).map(String::valueOf).orElse(plain(a.getRatio()))
								+ " 股併一股"
						: " 一股拆" + plain(a.getRatio()) + "股";
				result.add(new PageNotice("系統已自動記錄：" + code + what + "（"
						+ a.sourceLabel() + "公告，恢復買賣 " + monthDay(a.getResumeDate()) + "）",
						"/stocks#trade-" + r.getTradeId()));
			}
			else {
				result.add(new PageNotice(code + " 在 " + monthDay(a.getResumeDate()) + " 有" + a.getKind().label()
						+ "公告，系統沒有自動記：" + r.getMessage(), splitFormUrl(code, a.getResumeDate())));
			}
		}
	}

	private void addDropAlerts(Long userId, List<PageNotice> result) {
		Map<Long, Long> held = new HashMap<>();
		List<Trade> mine = trades.findByUserIdAndVoidedFalse(userId);
		for (Trade t : mine) {
			held.merge(t.getStockId(), t.getType().signedShares(t.getShares()), Long::sum);
		}
		held.values().removeIf(shares -> shares <= 0);
		if (held.isEmpty()) {
			return;
		}
		LocalDate today = LocalDate.now(clock);
		for (StockPrice latest : prices.findLatestOnOrBefore(held.keySet(), today)) {
			Long stockId = latest.getStockId();
			LocalDate day = latest.getTradeDate();
			Optional<StockPrice> previous = prices.findLatestOnOrBefore(List.of(stockId), day.minusDays(1))
				.stream()
				.findFirst();
			Optional<BigDecimal> threshold = threshold(userId, day);
			if (previous.isEmpty() || threshold.isEmpty() || !PriceDropCalculator
				.droppedAtLeast(previous.get().getClosePrice(), latest.getClosePrice(), threshold.get())) {
				continue;
			}
			LocalDate previousDay = previous.get().getTradeDate();
			boolean announced = !announcements
				.findByStockIdAndResumeDateBetween(stockId, day.minusDays(NEARBY_DAYS), day.plusDays(NEARBY_DAYS))
				.isEmpty();
			boolean splitRecorded = mine.stream()
				.anyMatch(t -> t.getType() == TradeType.SPLIT && t.getStockId().equals(stockId)
						&& !t.getTradeDate().isBefore(previousDay) && !t.getTradeDate().isAfter(day));
			if (announced || splitRecorded || dismissals.existsByUserIdAndStockIdAndTradeDate(userId, stockId, day)) {
				continue;
			}
			String code = stocks.findById(stockId).map(Stock::getCode).orElse("");
			result.add(new PageNotice(code + " " + monthDay(day) + " 收盤比前一個交易日跌 "
					+ PriceDropCalculator.dropPercent(previous.get().getClosePrice(), latest.getClosePrice())
					+ "%，可能是分割或除權息，請對照券商 App", splitFormUrl(code, day),
					UriComponentsBuilder.fromPath("/stocks/split-alerts/dismiss")
						.queryParam("code", code)
						.queryParam("date", day)
						.build()
						.toUriString()));
		}
	}

	private Optional<BigDecimal> threshold(Long userId, LocalDate on) {
		List<RateCandidate> candidates = rates.findVisible(RateKind.SPLIT_ALERT_DROP, userId)
			.stream()
			.map(r -> new RateCandidate(r.getId(), r.getUserId(), r.getEffectiveDate(), r.getValue()))
			.toList();
		return EffectiveRateSelector.select(candidates, on).map(RateCandidate::value);
	}

	private static String splitFormUrl(String code, LocalDate date) {
		return UriComponentsBuilder.fromPath("/stocks/split")
			.queryParam("code", code)
			.queryParam("date", date)
			.build()
			.toUriString();
	}

	private static String monthDay(LocalDate date) {
		return date.getMonthValue() + "/" + date.getDayOfMonth();
	}

	private static String plain(BigDecimal ratio) {
		return ratio.stripTrailingZeros().toPlainString();
	}

}
