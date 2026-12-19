package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sideproject.stockledger.calculator.CapitalReductionCalculator;
import com.sideproject.stockledger.dto.CorporateActionResult;
import com.sideproject.stockledger.entity.PledgeCollateral;
import com.sideproject.stockledger.dto.ReductionForm;
import com.sideproject.stockledger.dto.TradeForm;
import com.sideproject.stockledger.entity.AdjustmentKind;
import com.sideproject.stockledger.entity.ReductionAlertDismissal;
import com.sideproject.stockledger.entity.Trade;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.PledgeCollateralRepository;
import com.sideproject.stockledger.repository.PriceAdjustmentEventRepository;
import com.sideproject.stockledger.repository.ReductionAlertDismissalRepository;
import com.sideproject.stockledger.security.CurrentUser;

/**
 * 減資（DR-105）：記一筆「減資」交易（減少的股數 ＝ 持股 − ⌊持股 × K ÷ 1000⌋），退還股款 ＝ 持股 × 每股退還現金（元以下捨去）
 * 進交割帳戶、總成本扣掉；彌補虧損的減資不退錢、不留帳戶。同一個交易裡把這檔的擔保股數一樣 × K ÷ 1000 捨去，改完擔保合計
 * 不能超過持股。比例和退款只用使用者照股東通知書填的數字。
 */
@Service
public class CapitalReductionService {

	static final String BAD_PER_THOUSAND = "每 1,000 股換發幾股要填 1～999 的整數";

	static final String BAD_REFUND = "每股退還現金要是 0 以上、最多 4 位小數";

	static final String NEED_ACCOUNT = "有退款，請選退款進哪個交割帳戶";

	private final TradeService trades;
	private final CashAccountService accounts;
	private final PledgeCollateralRepository collaterals;
	private final CurrentUser currentUser;
	private final PriceAdjustmentEventRepository events;
	private final ReductionAlertDismissalRepository dismissals;
	private final Clock clock;

	public CapitalReductionService(TradeService trades, CashAccountService accounts,
			PledgeCollateralRepository collaterals, CurrentUser currentUser, PriceAdjustmentEventRepository events,
			ReductionAlertDismissalRepository dismissals, Clock clock) {
		this.events = events;
		this.dismissals = dismissals;
		this.clock = clock;
		this.trades = trades;
		this.accounts = accounts;
		this.collaterals = collaterals;
		this.currentUser = currentUser;
	}

	@Transactional
	public CorporateActionResult record(ReductionForm form) {
		Integer k = form.perThousand();
		if (k == null || k < 1 || k > 999) {
			throw new TradeValidationException(BAD_PER_THOUSAND);
		}
		BigDecimal perShare = form.refundPerShare();
		if (perShare == null || perShare.signum() < 0 || perShare.stripTrailingZeros().scale() > 4) {
			throw new TradeValidationException(BAD_REFUND);
		}
		TradeService.HeldOn held = trades.heldOn(form.stockCode(), form.date());
		String code = held.stock().getCode();
		if (held.shares() <= 0) {
			throw new TradeValidationException(code + " 在 " + form.date() + " 沒有持股，不用記減資");
		}
		long after = CapitalReductionCalculator.afterReduction(held.shares(), k);
		if (after < 1) {
			throw new TradeValidationException(code + " 在 " + form.date() + " 持股 " + held.shares() + " 股，每 1,000 股換發 "
					+ k + " 股後不到 1 股");
		}
		BigDecimal refund = CapitalReductionCalculator.refund(held.shares(), perShare);
		Long accountId = refund.signum() > 0 ? form.accountId() : null;
		if (refund.signum() > 0 && accountId == null) {
			throw new TradeValidationException(NEED_ACCOUNT);
		}
		Trade trade = trades.createCorporateAction(new TradeForm(TradeType.CAPITAL_REDUCTION, form.date(), code, accountId,
				held.shares() - after, perShare, null, null, refund, List.of()));
		Long stockId = held.stock().getId();
		List<PledgeCollateral> mine = collaterals.findByUserId(currentUser.id()).stream()
			.filter(c -> c.getStockId().equals(stockId))
			.toList();
		long collateralBefore = mine.stream().mapToLong(PledgeCollateral::getShares).sum();
		mine.forEach(c -> {
				long scaled = CapitalReductionCalculator.afterReduction(c.getShares(), k);
				if (scaled < 1) {
					throw new TradeValidationException("擔保 " + c.getShares() + " 股 × " + k
							+ " ÷ 1,000 以後不到 1 股；請先到資金來源頁調整擔保股數再記減資");
				}
				c.setShares(scaled);
			});
		trades.checkCollateralNow(stockId, "擔保股數 × " + k + " ÷ 1,000 以後超過持股；請先到資金來源頁確認擔保股數再記減資");
		String accountName = accountId == null ? null : accounts.getMine(accountId).getName();
		return new CorporateActionResult(trade, held.shares(), after, refund, accountName, collateralBefore,
				mine.stream().mapToLong(PledgeCollateral::getShares).sum());
	}

	/** 減資提醒的「我已處理」：之後這筆官方減資不再提醒；重複按不報錯。不是減資事件 → NotFoundException。 */
	@Transactional
	public void dismissAlert(Long eventId) {
		events.findById(eventId)
			.filter(e -> e.getKind() == AdjustmentKind.REDUCTION)
			.orElseThrow(() -> new NotFoundException("找不到這筆減資"));
		Long userId = currentUser.id();
		if (!dismissals.existsByUserIdAndEventId(userId, eventId)) {
			dismissals.save(ReductionAlertDismissal.of(userId, eventId, LocalDateTime.now(clock)));
		}
	}

}
