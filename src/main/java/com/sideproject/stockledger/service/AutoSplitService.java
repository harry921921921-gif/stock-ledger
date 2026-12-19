package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.sideproject.stockledger.calculator.SplitRatioCalculator;
import com.sideproject.stockledger.dto.SplitForm;
import com.sideproject.stockledger.entity.AutoSplitOutcome;
import com.sideproject.stockledger.entity.AutoSplitRecord;
import com.sideproject.stockledger.entity.SplitKind;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockSplitAnnouncement;
import com.sideproject.stockledger.entity.Trade;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.AutoSplitRecordRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.repository.StockSplitAnnouncementRepository;
import com.sideproject.stockledger.repository.TradeRepository;
import com.sideproject.stockledger.security.CurrentUser;

/**
 * 股票分割自動記錄（spec 4.2-9、DR-072）：使用者打開總覽或股票頁時，由 Controller 在組畫面前呼叫 {@link #applyPending()}，
 * 用登入者的身分處理還沒處理過的分割公告。排程只抓公告、不碰個人資料，所以 user_id 仍然只從登入者來（不必擴大 DR-036 的例外）。
 * 記分割用的是手動記分割同一個方法（{@link StockSplitService#record}，DR-058），規則完全一樣。
 * 每筆公告各自一個交易：被規則擋下時那筆整個 rollback（持股、擔保股數都不變），另外記一筆「要使用者處理」。
 */
@Service
public class AutoSplitService {

	/** 只處理恢復買賣日在這天（含）以後的公告；更早的分割使用者已經手動記過（spec 4.2-9「起點」）。 */
	public static final String SINCE = "2026-11-26";

	/** 反分割只自動記恢復買賣日在這天（含）以後的公告（DR-105）；更早的使用者可能已經手動記過。 */
	public static final String REVERSE_SINCE = "2026-12-19";

	/** 「已經有分割」往前、往後找幾天的分割交易。 */
	private static final int NEARBY_DAYS = 7;

	private static final Logger log = LoggerFactory.getLogger(AutoSplitService.class);

	private final StockSplitAnnouncementRepository announcements;
	private final AutoSplitRecordRepository records;
	private final StockRepository stocks;
	private final TradeRepository tradeRepository;
	private final TradeService trades;
	private final StockSplitService splits;
	private final CurrentUser currentUser;
	private final TransactionTemplate transaction;
	private final Clock clock;
	private final LocalDate since;
	private final LocalDate reverseSince;

	/**
	 * @param reverseSince 反分割的起點，預設 {@link #REVERSE_SINCE}
	 * @param since 起點，預設 {@link #SINCE}；設定成屬性是為了測試能用過去的日期（記分割的日期不能晚於今天）。 */
	public AutoSplitService(StockSplitAnnouncementRepository announcements, AutoSplitRecordRepository records,
			StockRepository stocks, TradeRepository tradeRepository, TradeService trades, StockSplitService splits,
			CurrentUser currentUser, TransactionTemplate transaction, Clock clock,
			@Value("${app.auto-split.since:" + SINCE + "}") LocalDate since,
			@Value("${app.auto-split.reverse-since:" + REVERSE_SINCE + "}") LocalDate reverseSince) {
		this.announcements = announcements;
		this.records = records;
		this.stocks = stocks;
		this.tradeRepository = tradeRepository;
		this.trades = trades;
		this.splits = splits;
		this.currentUser = currentUser;
		this.transaction = new TransactionTemplate(transaction.getTransactionManager());
		this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.clock = clock;
		this.since = since;
		this.reverseSince = reverseSince;
	}

	/**
	 * 處理登入者還沒處理過、恢復買賣日在起點（預設 {@link #SINCE}）～今天的公告。一筆出錯（例如資料庫）只記 log，不影響其他筆，也不擋頁面。
	 *
	 * @return 這次自動記了幾筆分割
	 */
	public int applyPending() {
		Long userId = currentUser.id();
		LocalDate today = LocalDate.now(clock);
		if (today.isBefore(since)) {
			return 0;
		}
		int recorded = 0;
		for (StockSplitAnnouncement a : announcements.findByResumeDateBetweenOrderByResumeDateAscIdAsc(since, today)) {
			if (records.existsByUserIdAndAnnouncementId(userId, a.getId())) {
				continue;
			}
			try {
				if (apply(userId, a) == AutoSplitOutcome.RECORDED) {
					recorded++;
				}
			}
			catch (DataIntegrityViolationException ex) {
				// 同時開兩個頁面：另一個請求已經處理了這筆公告（auto_split_record 的 UNIQUE），這裡寫的已經 rollback
				log.info("分割公告 {} 已經由另一個請求處理", a.getId());
			}
			catch (RuntimeException ex) {
				log.error("分割公告 {} 自動記錄失敗，下次打開頁面會再試", a.getId(), ex);
			}
		}
		return recorded;
	}

	private AutoSplitOutcome apply(Long userId, StockSplitAnnouncement a) {
		Stock stock = stocks.findById(a.getStockId()).orElseThrow(() -> new NotFoundException("找不到股票"));
		LocalDateTime now = LocalDateTime.now(clock);
		Optional<String> reason = cannotAutoRecord(a);
		if (reason.isPresent()) {
			save(userId, a, AutoSplitOutcome.NEEDS_USER, null, reason.get(), now);
			return AutoSplitOutcome.NEEDS_USER;
		}
		try {
			AutoSplitOutcome outcome = transaction.execute(status -> applyInTransaction(userId, a, stock, now));
			return outcome;
		}
		catch (TradeValidationException ex) {
			// 擋下時分割與擔保股數都已經 rollback；另開交易記原因，讓使用者自己處理
			save(userId, a, AutoSplitOutcome.NEEDS_USER, null, ex.getMessage(), now);
			return AutoSplitOutcome.NEEDS_USER;
		}
	}

	private AutoSplitOutcome applyInTransaction(Long userId, StockSplitAnnouncement a, Stock stock,
			LocalDateTime now) {
		LocalDate dayBefore = a.getResumeDate().minusDays(1);
		long heldBefore = trades.heldOn(stock.getCode(), dayBefore).shares();
		if (heldBefore <= 0) {
			records.saveAndFlush(AutoSplitRecord.of(userId, a.getId(), AutoSplitOutcome.NOT_HELD, null, null, now));
			return AutoSplitOutcome.NOT_HELD;
		}
		if (hasNearbySplit(userId, stock.getId(), a)) {
			records.saveAndFlush(
					AutoSplitRecord.of(userId, a.getId(), AutoSplitOutcome.ALREADY_RECORDED, null, null, now));
			return AutoSplitOutcome.ALREADY_RECORDED;
		}
		if (trades.heldOn(stock.getCode(), a.getResumeDate()).shares() != heldBefore) {
			// 記分割會把恢復買賣當天的交易一起乘上比例（DR-058 是「那天（含）以前」），當天買賣的股數已經是分割後的
			records.saveAndFlush(AutoSplitRecord.of(userId, a.getId(), AutoSplitOutcome.NEEDS_USER, null,
					"恢復買賣當天（" + a.getResumeDate() + "）有這檔的交易，系統不確定那筆股數是" + a.getKind().label() + "前還是後，請自己記", now));
			return AutoSplitOutcome.NEEDS_USER;
		}
		boolean reverse = a.getKind() == SplitKind.REVERSE_SPLIT;
		int ratio = reverse ? SplitRatioCalculator.reverseWhole(a.getRatio()).orElseThrow() : a.getRatio().intValueExact();
		Trade split = splits.record(new SplitForm(a.getResumeDate(), stock.getCode(), ratio, reverse)).trade();
		records.saveAndFlush(
				AutoSplitRecord.of(userId, a.getId(), AutoSplitOutcome.RECORDED, split.getId(), null, now));
		return AutoSplitOutcome.RECORDED;
	}

	/** 比例不是 2～100 的整數、反分割在起點以前：系統不自動記（手動記也一樣限制，DR-058、DR-105）。 */
	private Optional<String> cannotAutoRecord(StockSplitAnnouncement a) {
		if (a.getKind() == SplitKind.REVERSE_SPLIT) {
			if (a.getResumeDate().isBefore(reverseSince)) {
				return Optional.of("反分割請用「分割／反分割」表單自己記");
			}
			if (SplitRatioCalculator.reverseWhole(a.getRatio()).isEmpty()) {
				return Optional.of("1 股變 " + a.getRatio().stripTrailingZeros().toPlainString()
						+ " 股，系統只能記 2～100 股併一股");
			}
			return Optional.empty();
		}
		BigDecimal ratio = a.getRatio();
		if (!SplitRatioCalculator.isAutoRecordable(ratio)) {
			return Optional.of("1 股變 " + ratio.stripTrailingZeros().toPlainString()
					+ " 股，系統只能記 2～100 的整數比例");
		}
		return Optional.empty();
	}

	/** 這檔在停止買賣日（沒有就用恢復買賣日前 7 天）～恢復買賣日後 7 天，已經有沒作廢的分割交易。 */
	private boolean hasNearbySplit(Long userId, Long stockId, StockSplitAnnouncement a) {
		LocalDate from = a.getHaltDate() != null ? a.getHaltDate() : a.getResumeDate().minusDays(NEARBY_DAYS);
		LocalDate to = a.getResumeDate().plusDays(NEARBY_DAYS);
		return tradeRepository.findByUserIdAndVoidedFalse(userId)
			.stream()
			.anyMatch(t -> (t.getType() == TradeType.SPLIT || t.getType() == TradeType.REVERSE_SPLIT) && t.getStockId().equals(stockId)
					&& !t.getTradeDate().isBefore(from) && !t.getTradeDate().isAfter(to));
	}

	private void save(Long userId, StockSplitAnnouncement a, AutoSplitOutcome outcome, Long tradeId, String message,
			LocalDateTime now) {
		transaction.executeWithoutResult(
				status -> records.saveAndFlush(AutoSplitRecord.of(userId, a.getId(), outcome, tradeId, message, now)));
	}

}
