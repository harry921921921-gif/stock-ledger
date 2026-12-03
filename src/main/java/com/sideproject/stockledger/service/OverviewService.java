package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sideproject.stockledger.calculator.ChartScaleCalculator;
import com.sideproject.stockledger.calculator.ChartScaleCalculator.Segment;
import com.sideproject.stockledger.calculator.MonthlyNetWorthChange;
import com.sideproject.stockledger.calculator.NetWorthCalculator;
import com.sideproject.stockledger.dto.FundingView;
import com.sideproject.stockledger.dto.HoldingRow;
import com.sideproject.stockledger.dto.LoanCard;
import com.sideproject.stockledger.dto.OverviewView;
import com.sideproject.stockledger.dto.OverviewView.ChangeBar;
import com.sideproject.stockledger.dto.OverviewView.DueReminder;
import com.sideproject.stockledger.dto.OverviewView.FlowRow;
import com.sideproject.stockledger.dto.OverviewView.NextPayment;
import com.sideproject.stockledger.dto.OverviewView.Slice;
import com.sideproject.stockledger.dto.StocksView;
import com.sideproject.stockledger.dto.TotalAssetsView;
import com.sideproject.stockledger.entity.CashMovement;
import com.sideproject.stockledger.entity.CashMovementType;

/**
 * 總覽頁（spec 第 3 節第 1 頁）：淨資產、某個月的淨資產變動拆解、報酬率、借款淨賺、維持率、資產與負債、本月資金移動、持股。
 * 只組合其他 Service 算好的數字；新的公式在 NetWorthCalculator。
 */
@Service
public class OverviewService {

	/** 本月資金移動要列的類型（spec 第 2 節：只改變資產形式、不改變財富）。 */
	private static final List<CashMovementType> FLOW_TYPES = List.of(CashMovementType.STOCK_BUY,
			CashMovementType.STOCK_SELL, CashMovementType.LOAN_DISBURSEMENT, CashMovementType.LOAN_PRINCIPAL,
			CashMovementType.TRANSFER);

	private static final YearMonth EARLIEST = YearMonth.of(2000, 1);

	/** 負債顏色 debt-1～4、持股顏色 h-1～6（設計文件 2026-11-26-terminal-style 第 2 節），超過就循環。 */
	private static final int DEBT_TONES = 4;

	private static final int HOLDING_TONES = 6;

	private final TotalAssetsService totalAssets;
	private final TradeService trades;
	private final LoanService loans;
	private final CashMovementService movements;
	private final Clock clock;
	private final NoticeService noticeService;

	public OverviewService(TotalAssetsService totalAssets, TradeService trades, LoanService loans,
			CashMovementService movements, Clock clock, NoticeService noticeService) {
		this.noticeService = noticeService;
		this.totalAssets = totalAssets;
		this.trades = trades;
		this.loans = loans;
		this.movements = movements;
		this.clock = clock;
	}

	/** month 為 null、晚於本月或早於 2000-01 時顯示本月。 */
	@Transactional(readOnly = true)
	public OverviewView view(YearMonth requested) {
		YearMonth current = YearMonth.from(LocalDate.now(clock));
		YearMonth month = requested == null || requested.isAfter(current) || requested.isBefore(EARLIEST) ? current
				: requested;
		TotalAssetsView assets = totalAssets.view();
		FundingView funding = loans.fundingView();
		StocksView stocks = trades.view();

		BigDecimal debt = funding.totalDebt();
		BigDecimal netWorth = NetWorthCalculator.netWorth(assets.totalAssets(), debt);
		BigDecimal loanNetGain = funding.loans().isEmpty() ? null
				: funding.loans().stream().map(LoanCard::netGain).reduce(BigDecimal.ZERO, BigDecimal::add);
		MonthlyNetWorthChange change = month.equals(current) ? assets.monthChange() : totalAssets.monthChange(month);
		return new OverviewView(netWorth, assets.totalAssets(),
				assets.stockValue(), assets.cash(), debt, funding.weightedRatePercent(),
				NetWorthCalculator.leveragePercent(debt, assets.totalAssets()).orElse(null), month,
				month.isAfter(EARLIEST) ? month.minusMonths(1) : null, month.equals(current) ? null : month.plusMonths(1),
				change, stocks.returnPercent(), loanNetGain, funding.account(), nextPayment(funding.loans()),
				assetRing(assets.stockValue(), assets.cash()), fundingRing(funding.loans(), netWorth),
				holdingRing(stocks.holdings()), changeBars(change),
				assets.reminders(), flows(month), stocks.holdings(), stocks.priceDate(),
				funding.loans().stream()
					.filter(LoanCard::dueSoon)
					.map(c -> new DueReminder(c.name(), c.dueDate(), c.daysToDue(), c.amountAtDue()))
					.toList(),
				noticeService.overviewNotices());
	}

	/** 還沒還清、有下次扣款日與金額的借款中，日期最早的那筆。 */
	static NextPayment nextPayment(List<LoanCard> loans) {
		return loans.stream()
			.filter(c -> !c.paidOff() && c.nextDue() != null && c.nextAmount() != null)
			.min(Comparator.comparing(LoanCard::nextDue))
			.map(c -> new NextPayment(c.name(), c.nextDue(), c.nextAmount(), c.payAccountName()))
			.orElse(null);
	}

	static List<Slice> assetRing(BigDecimal stockValue, BigDecimal cash) {
		List<Segment> seg = ChartScaleCalculator.ring(List.of(stockValue, cash));
		return List.of(slice("股票", stockValue, seg.get(0), "asset", null, null),
				slice("現金", cash, seg.get(1), "asset-2", null, null));
	}

	/** 總資產由誰出錢：每筆還沒還清的借款（各一個顏色，超過 4 筆循環）＋淨資產（自己的錢）。 */
	static List<Slice> fundingRing(List<LoanCard> loans, BigDecimal netWorth) {
		List<LoanCard> open = loans.stream().filter(c -> c.remaining().signum() > 0).toList();
		List<BigDecimal> values = new ArrayList<>(open.stream().map(LoanCard::remaining).toList());
		values.add(netWorth);
		List<Segment> seg = ChartScaleCalculator.ring(values);
		List<Slice> slices = new ArrayList<>();
		for (int i = 0; i < open.size(); i++) {
			LoanCard c = open.get(i);
			slices.add(slice(c.name(), c.remaining(), seg.get(i), "debt-" + (i % DEBT_TONES + 1), c, null));
		}
		slices.add(slice("淨資產（自己的錢）", netWorth, seg.get(open.size()), "own", null, null));
		return slices;
	}

	/** 持股比例：有市值的持股，市值大的在前，顏色循環 6 種。 */
	static List<Slice> holdingRing(List<HoldingRow> holdings) {
		List<HoldingRow> valued = holdings.stream()
			.filter(h -> h.marketValue() != null)
			.sorted(Comparator.comparing(HoldingRow::marketValue).reversed())
			.toList();
		List<Segment> seg = ChartScaleCalculator.ring(valued.stream().map(HoldingRow::marketValue).toList());
		List<Slice> slices = new ArrayList<>();
		for (int i = 0; i < valued.size(); i++) {
			HoldingRow h = valued.get(i);
			slices.add(slice(h.code(), h.marketValue(), seg.get(i), "h-" + (i % HOLDING_TONES + 1), null, h));
		}
		return slices;
	}

	/** 淨資產變動拆解：利息、支出是減項，畫面顯示負數。 */
	static List<ChangeBar> changeBars(MonthlyNetWorthChange c) {
		List<String> labels = List.of("股價漲跌（帳面）", "賣出損益", "配息（已扣二代健保）", "利息", "存入", "支出", "餘額調整");
		List<BigDecimal> amounts = List.of(c.priceChange(), c.realized(), c.dividends(), c.interest().negate(),
				c.deposits(), c.withdrawals().negate(), c.adjustments());
		List<BigDecimal> bars = ChartScaleCalculator.bars(amounts);
		List<ChangeBar> rows = new ArrayList<>();
		for (int i = 0; i < labels.size(); i++) {
			rows.add(new ChangeBar(labels.get(i), amounts.get(i), bars.get(i)));
		}
		return rows;
	}

	private static Slice slice(String label, BigDecimal amount, Segment s, String tone, LoanCard loan,
			HoldingRow holding) {
		return new Slice(label, amount, s.percent(), s.rest(), s.offset(), tone, loan, holding);
	}

	/** 這個月沒作廢的資金移動，依類型加總。 */
	private List<FlowRow> flows(YearMonth month) {
		Map<CashMovementType, BigDecimal> sums = new LinkedHashMap<>();
		FLOW_TYPES.forEach(t -> sums.put(t, BigDecimal.ZERO));
		for (CashMovement m : movements.listAll()) {
			if (!m.isVoided() && YearMonth.from(m.getMovementDate()).equals(month) && sums.containsKey(m.getType())) {
				sums.merge(m.getType(), m.getAmount(), BigDecimal::add);
			}
		}
		return sums.entrySet().stream()
			.filter(e -> e.getValue().signum() != 0)
			.map(e -> new FlowRow(e.getKey().label(), e.getValue().setScale(0, RoundingMode.HALF_UP)))
			.toList();
	}

}
