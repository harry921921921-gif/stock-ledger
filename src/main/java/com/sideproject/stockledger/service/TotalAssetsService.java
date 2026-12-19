package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sideproject.stockledger.calculator.CashEvent;
import com.sideproject.stockledger.calculator.CashLedger;
import com.sideproject.stockledger.calculator.CashLedgerCalculator;
import com.sideproject.stockledger.calculator.MonthlyCashChange;
import com.sideproject.stockledger.calculator.ChartScaleCalculator.Point;
import com.sideproject.stockledger.calculator.MonthlyNetWorthChange;
import com.sideproject.stockledger.calculator.NetWorthCalculator;
import com.sideproject.stockledger.calculator.NetWorthTrendCalculator;
import com.sideproject.stockledger.calculator.ShareCalculator;
import com.sideproject.stockledger.calculator.StockMetricsCalculator;
import com.sideproject.stockledger.dto.AccountCard;
import com.sideproject.stockledger.dto.AllocationRow;
import com.sideproject.stockledger.dto.Direction;
import com.sideproject.stockledger.dto.ItemMovements;
import com.sideproject.stockledger.dto.MovementRow;
import com.sideproject.stockledger.dto.MovementSearch;
import com.sideproject.stockledger.dto.NetWorthTrend;
import com.sideproject.stockledger.dto.NetWorthTrend.TrendPoint;
import com.sideproject.stockledger.dto.TotalAssetsView;
import com.sideproject.stockledger.entity.CashAccount;
import com.sideproject.stockledger.entity.CashMovement;
import com.sideproject.stockledger.entity.CashMovementType;
import com.sideproject.stockledger.entity.RateKind;
import com.sideproject.stockledger.entity.Loan;
import com.sideproject.stockledger.entity.RecurringItem;

/**
 * 總資產頁（spec 第 3 節第 2 頁、4.3、4.6）。所有數字在這裡算好，模板只顯示。
 * 股票用最新收盤價的市值（還沒有股價的用成本）。
 */
@Service
public class TotalAssetsService {

	/** 超過幾天沒對帳要提醒（spec 4.6-7）：資料庫查不到個人設定時的保底值（DR-087）。 */
	static final int DEFAULT_RECONCILE_REMINDER_DAYS = 30;

	private static final int RECENT_COUNT = 10;

	/** 資產配置裡現金帳戶合成的那一列。 */
	static final String CASH_LABEL = "現金";

	private static final int MAX_SEARCH_LENGTH = 50;

	private final CashAccountService accounts;
	private final CashMovementService movements;
	private final RecurringItemService recurringItems;
	private final LoanService loans;
	private final TradeService trades;
	private final PledgeStatusService pledgeStatus;
	private final MoneyFormatter money;
	private final RateSettingService rateSettings;
	private final Clock clock;

	public TotalAssetsService(CashAccountService accounts, CashMovementService movements,
			RecurringItemService recurringItems, LoanService loans, TradeService trades, PledgeStatusService pledgeStatus, MoneyFormatter money,
			RateSettingService rateSettings,
			Clock clock) {
		this.pledgeStatus = pledgeStatus;
		this.rateSettings = rateSettings;
		this.trades = trades;
		this.loans = loans;
		this.accounts = accounts;
		this.movements = movements;
		this.recurringItems = recurringItems;
		this.money = money;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public TotalAssetsView view() {
		LocalDate today = LocalDate.now(clock);
		List<CashAccount> myAccounts = accounts.listMine();
		List<CashEvent> events = movements.activeEvents();
		CashLedger ledger = CashLedgerCalculator.compute(events, today);

		BigDecimal cash = myAccounts.stream().map(a -> balanceOf(ledger, a.getId())).reduce(BigDecimal.ZERO,
				BigDecimal::add);
		List<TradeService.HoldingValue> holdings = trades.holdingValues();
		BigDecimal stockValue = holdings.stream().map(TradeService.HoldingValue::value).reduce(BigDecimal.ZERO,
				BigDecimal::add);
		BigDecimal total = cash.add(stockValue);

		// 每檔股票一列；所有現金帳戶合成一列「現金」（各帳戶在下面的帳戶卡片分開列）
		Stream<AllocationRow> cashRow = myAccounts.isEmpty() ? Stream.empty()
				: Stream.of(new AllocationRow(CASH_LABEL, cash, share(cash, total)));
		List<AllocationRow> allocation = Stream.concat(
				holdings.stream().map(h -> new AllocationRow(h.label(), h.value(), share(h.value(), total))), cashRow)
			.sorted(Comparator.comparing(AllocationRow::amount).reversed().thenComparing(AllocationRow::name))
			.toList();

		int reconcileDays = rateSettings.reminderDays(RateKind.RECONCILE_REMINDER_DAYS, DEFAULT_RECONCILE_REMINDER_DAYS);
		List<AccountCard> cards = myAccounts.stream().map(a -> card(a, ledger, events, today, reconcileDays)).toList();
		MonthlyNetWorthChange monthChange = monthChange(events, YearMonth.from(today));

		List<MovementRow> recent = rows(movements.listAll().stream().filter(m -> !m.isVoided()).limit(RECENT_COUNT)
			.toList(), myAccounts, ledger);

		return new TotalAssetsView(total, stockValue, pledgedValue(holdings), cash, myAccounts.size(), share(cash, total), monthChange,
				allocation, cards, recent, recurringItems.overdueReminders());
	}

	/** 質押中的股票市值：Σ 質押中擔保股數 × 最新收盤價；沒有收盤價的那檔不算（只是另外標示，不影響總資產）。 */
	private BigDecimal pledgedValue(List<TradeService.HoldingValue> holdings) {
		Map<Long, Long> pledged = pledgeStatus.pledgedSharesByStock();
		return holdings.stream()
			.filter(h -> h.price() != null && pledged.containsKey(h.stockId()))
			.map(h -> StockMetricsCalculator.marketValue(pledged.get(h.stockId()), h.price()))
			.reduce(BigDecimal.ZERO, BigDecimal::add)
			.setScale(0, RoundingMode.HALF_UP);
	}

	/** 某個月的淨資產變動（總資產頁、總覽共用）：現金部分＋應計利息＋股價漲跌與賣出損益。 */
	MonthlyNetWorthChange monthChange(List<CashEvent> events, YearMonth month) {
		MonthlyCashChange cash = CashLedgerCalculator.monthlyChange(events, month)
			.withInterest(loans.accruedInterest(month));
		return MonthlyNetWorthChange.of(cash, trades.monthlyChange(month));
	}

	/** 某個月的淨資產變動（總覽切換月份用）。 */
	@Transactional(readOnly = true)
	public MonthlyNetWorthChange monthChange(YearMonth month) {
		return monthChange(movements.activeEvents(), month);
	}

	/** 全部異動頁：某個月的所有異動（含作廢的），新的在前。 */
	@Transactional(readOnly = true)
	public List<MovementRow> movements(YearMonth month) {
		LocalDate today = LocalDate.now(clock);
		CashLedger ledger = CashLedgerCalculator.compute(movements.activeEvents(), today);
		List<CashMovement> inMonth = movements.listAll().stream()
			.filter(m -> YearMonth.from(m.getMovementDate()).equals(month))
			.toList();
		return rows(inMonth, accounts.listMine(), ledger);
	}

	/**
	 * 全部異動頁的備註搜尋（spec 4.6-9）：所有月份裡備註包含搜尋字的異動（不分大小寫、去掉前後空白），
	 * 含作廢的，新的在前。搜尋字是空白時沒有結果；太長時回傳錯誤訊息，不丟例外（畫面照樣顯示）。
	 */
	@Transactional(readOnly = true)
	public MovementSearch search(String query) {
		String text = query == null ? "" : query.strip();
		if (text.length() > MAX_SEARCH_LENGTH) {
			return new MovementSearch(text, List.of(), "搜尋字最多 50 個字");
		}
		if (text.isEmpty()) {
			return new MovementSearch(text, List.of(), null);
		}
		CashLedger ledger = CashLedgerCalculator.compute(movements.activeEvents(), LocalDate.now(clock));
		return new MovementSearch(text, rows(movements.searchByNote(text), accounts.listMine(), ledger), null);
	}

	/** 全部異動頁依固定項目篩選：這個項目產生的所有異動（含作廢的），新的在前。別人的項目 → NotFoundException。 */
	@Transactional(readOnly = true)
	public ItemMovements byRecurringItem(Long itemId) {
		RecurringItem item = recurringItems.find(itemId);
		CashLedger ledger = CashLedgerCalculator.compute(movements.activeEvents(), LocalDate.now(clock));
		return new ItemMovements(item.getId(), item.getName(),
				rows(movements.listByRecurringItem(item.getId()), accounts.listMine(), ledger), "/recurring", "回固定收支");
	}

	/** 全部異動頁依借款篩選：這筆借款的撥款、還本、利息（含作廢的），新的在前。別人的借款 → NotFoundException。 */
	@Transactional(readOnly = true)
	public ItemMovements byLoan(Long loanId) {
		Loan loan = loans.find(loanId);
		CashLedger ledger = CashLedgerCalculator.compute(movements.activeEvents(), LocalDate.now(clock));
		return new ItemMovements(loan.getId(), loan.getName(),
				rows(movements.listByLoan(loan.getId()), accounts.listMine(), ledger), "/funding", "回資金來源");
	}

	/** 某個帳戶今天的系統推算餘額（輸入實際餘額時給使用者對照）。別人的帳戶 → NotFoundException。 */
	@Transactional(readOnly = true)
	public BigDecimal systemBalance(Long accountId) {
		accounts.getMine(accountId);
		return balanceOf(CashLedgerCalculator.compute(movements.activeEvents(), LocalDate.now(clock)), accountId);
	}

	private AccountCard card(CashAccount account, CashLedger ledger, List<CashEvent> events, LocalDate today,
			int reconcileDays) {
		BigDecimal balance = balanceOf(ledger, account.getId());
		CashEvent last = ledger.lastReconciliation().get(account.getId());
		LocalDate opening = events.stream()
			.filter(e -> e.type() == CashMovementType.OPENING && e.accountId().equals(account.getId()))
			.map(CashEvent::date)
			.findFirst()
			.orElse(null);
		// 從上次對帳日 → 初始現金餘額日 → 帳戶建立日起算
		LocalDate since = last != null ? last.date() : opening != null ? opening : account.getCreatedAt().toLocalDate();
		boolean overdue = ChronoUnit.DAYS.between(since, today) > reconcileDays;
		return new AccountCard(account.getId(), account.getName(), account.getType().label(), balance,
				last == null ? null : last.date(), last == null ? null : ledger.adjustments().get(last.id()), overdue,
				balance.signum() < 0, opening != null, reconcileDays);
	}

	private List<MovementRow> rows(List<CashMovement> list, List<CashAccount> myAccounts, CashLedger ledger) {
		Map<Long, String> names = myAccounts.stream()
			.collect(Collectors.toMap(CashAccount::getId, CashAccount::getName));
		Set<Long> revised = movements.revisedIds();
		Map<Long, LocalDate> openingDates = new HashMap<>();
		myAccounts.forEach(a -> movements.openingDate(a.getId()).ifPresent(d -> openingDates.put(a.getId(), d)));
		return list.stream()
			.map(m -> row(m, names, ledger, revised.contains(m.getId()), CashLedgerCalculator
				.coveredByOpening(m.getType(), m.getAccountId(), m.getMovementDate(), openingDates)))
			.toList();
	}

	private MovementRow row(CashMovement m, Map<Long, String> names, CashLedger ledger, boolean revised,
			boolean beforeOpening) {
		Function<Long, String> name = id -> names.getOrDefault(id, "（已刪除的帳戶）");
		String label = m.getType() == CashMovementType.TRANSFER
				? name.apply(m.getAccountId()) + " → " + name.apply(m.getToAccountId())
				: name.apply(m.getAccountId());
		String description = m.getType().label() + (m.getNote() == null ? "" : " · " + m.getNote());
		BigDecimal amount = m.getAmount();
		Direction direction = switch (m.getType()) {
			case DEPOSIT, LOAN_DISBURSEMENT, STOCK_SELL, STOCK_REDUCTION, DIVIDEND -> Direction.IN;
			case WITHDRAWAL, LOAN_PRINCIPAL, LOAN_INTEREST, LOAN_FEE, STOCK_BUY -> Direction.OUT;
			case OPENING, TRANSFER -> Direction.NEUTRAL;
			case RECONCILE -> Direction.NEUTRAL;
		};
		if (m.getType() == CashMovementType.RECONCILE) {
			description = "餘額調整（實際餘額 " + money.plain(m.getActualBalance()) + "）";
			BigDecimal adjustment = m.isVoided() ? null : ledger.adjustments().get(m.getId());
			amount = adjustment == null ? null : adjustment.abs();
			direction = adjustment == null || adjustment.signum() == 0 ? Direction.NEUTRAL
					: adjustment.signum() > 0 ? Direction.IN : Direction.OUT;
		}
		return new MovementRow(m.getId(), m.getMovementDate(), label, description, amount, direction, revised,
				m.isVoided(), m.getType().isTrade(), beforeOpening);
	}


	/** 走勢圖：今天加上過去 11 個月的月底，共 12 個點（DR-091）。 */
	static final int TREND_POINTS = 12;

	/**
	 * 總資產走勢圖（DR-091）：每個點的總資產 ＝ 那天的股票市值（那天以前最新的收盤價；沒有收盤價用成本）＋ 那天的現金餘額，
	 * 淨資產 ＝ 總資產 − 那天的借款剩餘本金。從第一筆資料（現金異動、交易、借款）的那個月開始。
	 */
	@Transactional(readOnly = true)
	public NetWorthTrend trend() {
		LocalDate today = LocalDate.now(clock);
		List<CashEvent> events = movements.activeEvents();
		Optional<LocalDate> first = Stream.of(events.stream().map(CashEvent::date).min(Comparator.naturalOrder()),
				trades.firstTradeDate(), loans.firstLoanDate())
			.flatMap(Optional::stream)
			.min(Comparator.naturalOrder());
		if (first.isEmpty() || first.get().isAfter(today)) {
			return new NetWorthTrend(List.of(), "", "", BigDecimal.ZERO, BigDecimal.ZERO);
		}
		List<LocalDate> days = NetWorthTrendCalculator.days(first.get(), today, TREND_POINTS);
		Map<LocalDate, BigDecimal> stockValues = trades.stockValuesOn(days);
		List<CashAccount> myAccounts = accounts.listMine();
		List<BigDecimal> assets = new ArrayList<>();
		List<BigDecimal> debts = new ArrayList<>();
		List<BigDecimal> nets = new ArrayList<>();
		for (LocalDate day : days) {
			CashLedger ledger = CashLedgerCalculator.compute(events, day);
			BigDecimal cash = myAccounts.stream().map(a -> balanceOf(ledger, a.getId())).reduce(BigDecimal.ZERO,
					BigDecimal::add);
			BigDecimal total = stockValues.get(day).add(cash);
			BigDecimal debt = loans.debtOn(day);
			assets.add(total);
			debts.add(debt);
			nets.add(NetWorthCalculator.netWorth(total, debt));
		}
		BigDecimal top = Stream.concat(assets.stream(), nets.stream()).max(Comparator.naturalOrder()).orElseThrow();
		BigDecimal bottom = Stream.concat(assets.stream(), nets.stream()).min(Comparator.naturalOrder()).orElseThrow();
		List<Point> assetPoints = NetWorthTrendCalculator.line(assets, bottom, top);
		List<Point> netPoints = NetWorthTrendCalculator.line(nets, bottom, top);
		List<TrendPoint> points = new ArrayList<>();
		for (int i = 0; i < days.size(); i++) {
			points.add(new TrendPoint(days.get(i), assets.get(i), debts.get(i), nets.get(i), assetPoints.get(i).x(),
					assetPoints.get(i).y(), netPoints.get(i).y()));
		}
		return new NetWorthTrend(points, polyline(assetPoints), polyline(netPoints), top, bottom);
	}

	private static String polyline(List<Point> points) {
		return points.stream().map(p -> p.x().toPlainString() + "," + p.y().toPlainString())
			.collect(Collectors.joining(" "));
	}
	private static BigDecimal balanceOf(CashLedger ledger, Long accountId) {
		return ledger.balances().getOrDefault(accountId, BigDecimal.ZERO);
	}

	private static BigDecimal share(BigDecimal part, BigDecimal total) {
		return ShareCalculator.percent(part, total).orElse(null);
	}

}
