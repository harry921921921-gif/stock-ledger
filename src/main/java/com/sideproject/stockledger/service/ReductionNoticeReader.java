package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import com.sideproject.stockledger.dto.PageNotice;
import com.sideproject.stockledger.entity.AdjustmentKind;
import com.sideproject.stockledger.entity.PriceAdjustmentEvent;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.Trade;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.PriceAdjustmentEventRepository;
import com.sideproject.stockledger.repository.ReductionAlertDismissalRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.repository.TradeRepository;

/**
 * 減資提醒（spec 4.2-11、DR-105），給 {@link NoticeService} 用；只讀 Repository，不依賴任何 Service（避免循環依賴）。
 * 官方減資恢復買賣參考價表（共用資料 PriceAdjustmentEvent）有一筆、恢復買賣前一天持有這檔：恢復買賣日後 30 天內提醒，
 * 請使用者照股東通知書記一筆減資（官方表沒有換發比例與退款，系統不猜）。前後 7 天已經記了減資、或按過「我已處理」就不提醒。
 */
@Component
class ReductionNoticeReader {

	/** 只提醒這天（含）以後恢復買賣的減資；更早的使用者在功能上線前就自己處理了。 */
	static final LocalDate SINCE = LocalDate.of(2026, 12, 19);

	/** 恢復買賣日後顯示幾天。 */
	private static final int SHOW_DAYS = 30;

	/** 恢復買賣日前後幾天內有減資交易，就當作已經記了。 */
	private static final int NEARBY_DAYS = 7;

	private final PriceAdjustmentEventRepository events;
	private final StockRepository stocks;
	private final TradeRepository trades;
	private final ReductionAlertDismissalRepository dismissals;
	private final Clock clock;

	ReductionNoticeReader(PriceAdjustmentEventRepository events, StockRepository stocks, TradeRepository trades,
			ReductionAlertDismissalRepository dismissals, Clock clock) {
		this.events = events;
		this.stocks = stocks;
		this.trades = trades;
		this.dismissals = dismissals;
		this.clock = clock;
	}

	List<PageNotice> notices(Long userId) {
		LocalDate today = LocalDate.now(clock);
		LocalDate from = today.minusDays(SHOW_DAYS).isAfter(SINCE) ? today.minusDays(SHOW_DAYS) : SINCE;
		if (from.isAfter(today)) {
			return List.of();
		}
		List<PageNotice> result = new ArrayList<>();
		List<PriceAdjustmentEvent> found = events.findByKindAndEventDateBetweenOrderByEventDate(AdjustmentKind.REDUCTION,
				from, today);
		if (found.isEmpty()) {
			return result;
		}
		List<Trade> mine = trades.findByUserIdAndVoidedFalse(userId);
		for (PriceAdjustmentEvent e : found) {
			LocalDate resume = e.getEventDate();
			long held = mine.stream()
				.filter(t -> t.getStockId().equals(e.getStockId()) && t.getTradeDate().isBefore(resume))
				.mapToLong(t -> t.getType().signedShares(t.getShares()))
				.sum();
			boolean recorded = mine.stream()
				.anyMatch(t -> t.getType() == TradeType.CAPITAL_REDUCTION && t.getStockId().equals(e.getStockId())
						&& !t.getTradeDate().isBefore(resume.minusDays(NEARBY_DAYS))
						&& !t.getTradeDate().isAfter(resume.plusDays(NEARBY_DAYS)));
			if (held <= 0 || recorded || dismissals.existsByUserIdAndEventId(userId, e.getId())) {
				continue;
			}
			Stock stock = stocks.findById(e.getStockId()).orElse(null);
			if (stock == null) {
				continue;
			}
			result.add(new PageNotice(stock.getCode() + " " + stock.getName() + " " + resume.getMonthValue() + "/"
					+ resume.getDayOfMonth() + " 恢復買賣（減資：前收盤 " + price(e.getPreClose()) + "、參考價 "
					+ price(e.getRefPrice()) + "），請照股東通知書記一筆減資",
					UriComponentsBuilder.fromPath("/stocks/reduction")
						.queryParam("code", stock.getCode())
						.queryParam("date", resume)
						.build()
						.toUriString(),
					UriComponentsBuilder.fromPath("/stocks/reduction-alerts/dismiss")
						.queryParam("eventId", e.getId())
						.build()
						.toUriString(),
					"我已處理"));
		}
		return result;
	}

	/** 價格去掉多餘的 0，小數不足 2 位補到 2 位（40.1500 → 40.15、40 → 40.00）。 */
	private static String price(BigDecimal p) {
		BigDecimal s = p.stripTrailingZeros();
		return (s.scale() < 2 ? s.setScale(2, RoundingMode.UNNECESSARY) : s).toPlainString();
	}

}
