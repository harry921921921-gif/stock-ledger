package com.sideproject.stockledger.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sideproject.stockledger.calculator.CashFlowCalculator;
import com.sideproject.stockledger.dto.CashFlowView;

/**
 * 現金流頁（現金流設計文件 7）：把配息、固定收支、借款三個 Service 吐出的預計進出合起來，交給
 * {@link CashFlowCalculator} 依月份加總。唯讀、不存任何結果；三個 Service 都只讀登入者的資料。
 */
@Service
public class CashFlowService {

	/** 本月起往後幾個月。 */
	static final int MONTHS = 12;

	private final TradeService trades;
	private final RecurringItemService recurring;
	private final LoanService loans;
	private final Clock clock;

	public CashFlowService(TradeService trades, RecurringItemService recurring, LoanService loans, Clock clock) {
		this.trades = trades;
		this.recurring = recurring;
		this.loans = loans;
		this.clock = clock;
	}

	/** 本月起 12 個月；本月只算今天以後的（已經發生的在全部異動頁）。 */
	@Transactional(readOnly = true)
	public CashFlowView view() {
		LocalDate today = today();
		CashFlowCalculator.Result r = result(today);
		return new CashFlowView(r.months(), r.total(), r.dividendTotal(), r.interestTotal(),
				r.coveragePercent().orElse(null), r.tightest(), YearMonth.from(today));
	}

	/** 總覽小卡：未來 12 個月結餘最少的月份；每個月都是 0（沒有任何進出）時為 empty。 */
	@Transactional(readOnly = true)
	public Optional<CashFlowCalculator.Month> tightestMonth() {
		CashFlowCalculator.Result r = result(today());
		boolean allZero = r.months().stream().allMatch(m -> m.balance().signum() == 0);
		return allZero ? Optional.empty() : Optional.of(r.tightest());
	}

	private CashFlowCalculator.Result result(LocalDate from) {
		YearMonth first = YearMonth.from(from);
		YearMonth through = first.plusMonths(MONTHS - 1L);
		List<CashFlowCalculator.Line> lines = new ArrayList<>();
		lines.addAll(trades.dividendCashFlowLines(from, through));
		lines.addAll(recurring.cashFlowLines(from, through));
		lines.addAll(loans.cashFlowLines(from, through));
		return CashFlowCalculator.summarize(lines, first, MONTHS);
	}

	private LocalDate today() {
		return LocalDate.now(clock);
	}

}
