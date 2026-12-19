package com.sideproject.stockledger.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sideproject.stockledger.dto.SplitForm;
import com.sideproject.stockledger.entity.PledgeCollateral;
import com.sideproject.stockledger.entity.Trade;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.dto.TradeForm;
import com.sideproject.stockledger.repository.PledgeCollateralRepository;
import com.sideproject.stockledger.security.CurrentUser;

/**
 * 股票分割（DR-058，2026-11-19）：使用者的 00662 在 2026-11-17 一股拆成五股，系統原本沒有分割，報酬率 −80%、維持率跳追繳線。
 * 記一筆「分割」交易（增加的股數 ＝ 分割日持股 × (比例 − 1)，金額 0、不扣錢、總成本不變），同一個交易裡把這檔所有擔保股數
 * × 比例（擔保股數是設定值、不是事件，所以要跟著改）；改完擔保合計不能超過持股。不算配股：沒有二代健保、不算配息。
 * 作廢分割照一般作廢（擔保會超過持股而被擋下，要先改小擔保）。
 */
@Service
public class StockSplitService {

	static final String BAD_RATIO = "一股變成幾股要填 2～100 的整數（例如一股拆成五股填 5）";

	private final TradeService trades;
	private final PledgeCollateralRepository collaterals;
	private final CurrentUser currentUser;

	public StockSplitService(TradeService trades, PledgeCollateralRepository collaterals, CurrentUser currentUser) {
		this.trades = trades;
		this.collaterals = collaterals;
		this.currentUser = currentUser;
	}

	@Transactional
	public Trade record(SplitForm form) {
		Integer ratio = form.ratio();
		if (ratio == null || ratio < 2 || ratio > 100) {
			throw new TradeValidationException(BAD_RATIO);
		}
		TradeService.HeldOn held = trades.heldOn(form.stockCode(), form.date());
		if (held.shares() <= 0) {
			throw new TradeValidationException(held.stock().getCode() + " 在 " + form.date() + " 沒有持股，不用記分割");
		}
		Trade split = trades.createCorporateAction(new TradeForm(TradeType.SPLIT, form.date(), held.stock().getCode(), null,
				held.shares() * (ratio - 1), null, null, null, null, List.of()));
		Long stockId = held.stock().getId();
		collaterals.findByUserId(currentUser.id())
			.stream()
			.filter(c -> c.getStockId().equals(stockId))
			.forEach(c -> c.setShares(c.getShares() * ratio));
		trades.checkCollateralNow(stockId, "擔保股數乘上 " + ratio + " 以後超過持股；這檔的擔保可能已經是分割後的股數，"
				+ "請先到資金來源頁確認擔保股數再記分割");
		return split;
	}

}
