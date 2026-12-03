package com.sideproject.stockledger.service;

import java.time.LocalDate;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sideproject.stockledger.entity.SplitAlertDismissal;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.repository.SplitAlertDismissalRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.security.CurrentUser;

/** 使用者按「不是分割」關掉跌幅提醒（spec 4.2-9、DR-072）：同一檔同一天只記一次。 */
@Service
public class SplitAlertService {

	private final SplitAlertDismissalRepository dismissals;
	private final StockRepository stocks;
	private final CurrentUser currentUser;

	public SplitAlertService(SplitAlertDismissalRepository dismissals, StockRepository stocks,
			CurrentUser currentUser) {
		this.dismissals = dismissals;
		this.stocks = stocks;
		this.currentUser = currentUser;
	}

	@Transactional
	public void dismiss(String stockCode, LocalDate date) {
		if (stockCode == null || date == null) {
			throw new TradeValidationException("缺少股票代號或日期");
		}
		Stock stock = stocks.findByCode(stockCode.strip())
			.orElseThrow(() -> new TradeValidationException("找不到這個上市或上櫃股票代號"));
		Long userId = currentUser.id();
		if (!dismissals.existsByUserIdAndStockIdAndTradeDate(userId, stock.getId(), date)) {
			dismissals.save(SplitAlertDismissal.of(userId, stock.getId(), date));
		}
	}

}
