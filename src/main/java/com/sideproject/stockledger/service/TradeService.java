package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sideproject.stockledger.calculator.CashFlowCalculator;
import com.sideproject.stockledger.calculator.DividendScheduleCalculator;
import com.sideproject.stockledger.calculator.DividendScheduleCalculator.ExDividend;
import com.sideproject.stockledger.calculator.FeeCalculator;
import com.sideproject.stockledger.calculator.LoanUsage;
import com.sideproject.stockledger.calculator.MonthlyStockChange;
import com.sideproject.stockledger.calculator.MonthlyStockChangeCalculator;
import com.sideproject.stockledger.calculator.Portfolio;
import com.sideproject.stockledger.calculator.PortfolioCalculator;
import com.sideproject.stockledger.calculator.Position;
import com.sideproject.stockledger.calculator.RealizedSale;
import com.sideproject.stockledger.calculator.StockMetricsCalculator;
import com.sideproject.stockledger.calculator.DividendIncome;
import com.sideproject.stockledger.calculator.XirrCalculator;
import com.sideproject.stockledger.calculator.NetWorthTrendCalculator;
import com.sideproject.stockledger.calculator.TradeEvent;
import com.sideproject.stockledger.dto.VoidResult;
import com.sideproject.stockledger.dto.ActualCell;
import com.sideproject.stockledger.dto.AllocationCut;
import com.sideproject.stockledger.dto.AllocationLine;
import com.sideproject.stockledger.dto.DividendForm;
import com.sideproject.stockledger.dto.DividendOutlook;
import com.sideproject.stockledger.dto.DividendRecordRow;
import com.sideproject.stockledger.dto.DividendSuggestion;
import com.sideproject.stockledger.dto.HoldingRow;
import com.sideproject.stockledger.dto.AnnualizedReturn;
import com.sideproject.stockledger.dto.LoanPurchaseLine;
import com.sideproject.stockledger.dto.SaleRow;
import com.sideproject.stockledger.dto.StocksView;
import com.sideproject.stockledger.dto.TradeForm;
import com.sideproject.stockledger.dto.TradeRow;
import com.sideproject.stockledger.entity.CashAccount;
import com.sideproject.stockledger.entity.ActualBasis;
import com.sideproject.stockledger.entity.CashMovement;
import com.sideproject.stockledger.entity.PledgeCollateral;
import com.sideproject.stockledger.entity.CashMovementType;
import com.sideproject.stockledger.entity.Dividend;
import com.sideproject.stockledger.entity.Loan;
import com.sideproject.stockledger.entity.RateKind;
import com.sideproject.stockledger.entity.SourceAllocation;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockMarket;
import com.sideproject.stockledger.entity.StockPrice;
import com.sideproject.stockledger.entity.Trade;
import com.sideproject.stockledger.entity.TradeRevision;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.AutoSplitRecordRepository;
import com.sideproject.stockledger.repository.CashAccountRepository;
import com.sideproject.stockledger.repository.CashMovementRepository;
import com.sideproject.stockledger.repository.DividendRepository;
import com.sideproject.stockledger.repository.LoanRepository;
import com.sideproject.stockledger.repository.SourceAllocationRepository;
import com.sideproject.stockledger.repository.PledgeCollateralRepository;
import com.sideproject.stockledger.repository.StockPriceRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.repository.TradeRepository;
import com.sideproject.stockledger.repository.TradeRevisionRepository;
import com.sideproject.stockledger.security.CurrentUser;

/**
 * 股票交易（設計文件 2026-10-23-stocks、spec 4.1、4.2、4.4、4.7、5.1～5.6）：期初持股、買進、賣出、配股、配息入帳、
 * 修改與作廢，以及股票頁的數字。買進與賣出自動記一筆交割戶的現金異動。
 * 方法參數故意沒有 userId：一律用 {@link CurrentUser#id()}；別人的交易、帳戶、借款在這裡等於「不存在」（404）。
 */
@Service
public class TradeService {

	private static final LocalDate MIN_DATE = LocalDate.of(2000, 1, 1);
	private static final BigDecimal MAX_AMOUNT = new BigDecimal("1e12");
	private static final BigDecimal MAX_PRICE = new BigDecimal("1e8");
	private static final long MAX_SHARES = 1_000_000_000_000L;
	private static final int RECENT_SALES = 10;
	/** 除息後多久內還沒記入帳就提醒：故意放寬，抓晚發或晚記的配息；資料庫查不到個人設定時的保底值（DR-087）。 */
	private static final int DEFAULT_SUGGEST_DAYS = 180;

	/** 個人費率沒設定時的預設（spec 第 5 節：最低手續費整股 20 元、零股 1 元；沒有折扣）。 */
	private static final BigDecimal DEFAULT_DISCOUNT = BigDecimal.ONE;
	private static final BigDecimal DEFAULT_MIN_FEE_BOARD = new BigDecimal("20");
	private static final BigDecimal DEFAULT_MIN_FEE_ODD = BigDecimal.ONE;

	static final String OVERSOLD = "賣出股數超過持有股數";

	private final TradeRepository trades;
	private final TradeRevisionRepository revisions;
	private final SourceAllocationRepository allocations;
	private final StockRepository stocks;
	private final StockPriceRepository prices;
	private final DividendRepository dividends;
	private final CashAccountRepository accounts;
	private final CashMovementRepository movements;
	private final CashMovementService cashMovements;
	private final LoanRepository loans;
	private final RateSettingService rates;
	private final MoneyFormatter money;
	private final CurrentUser currentUser;
	private final NoticeService noticeService;
	private final Clock clock;
	private final PortfolioReader portfolioReader;
	private final PledgeStatusService pledgeStatus;
	private final AutoSplitRecordRepository autoSplitRecords;
	private final PledgeCollateralRepository collaterals;

	public TradeService(TradeRepository trades, TradeRevisionRepository revisions,
			SourceAllocationRepository allocations, StockRepository stocks, StockPriceRepository prices,
			DividendRepository dividends, CashAccountRepository accounts, CashMovementRepository movements,
			CashMovementService cashMovements, LoanRepository loans,
			RateSettingService rates, MoneyFormatter money, CurrentUser currentUser, Clock clock, PortfolioReader portfolioReader,
			PledgeStatusService pledgeStatus, NoticeService noticeService, AutoSplitRecordRepository autoSplitRecords,
			PledgeCollateralRepository collaterals) {
		this.autoSplitRecords = autoSplitRecords;
		this.collaterals = collaterals;
		this.noticeService = noticeService;
		this.pledgeStatus = pledgeStatus;
		this.portfolioReader = portfolioReader;
		this.trades = trades;
		this.revisions = revisions;
		this.allocations = allocations;
		this.stocks = stocks;
		this.prices = prices;
		this.dividends = dividends;
		this.accounts = accounts;
		this.movements = movements;
		this.cashMovements = cashMovements;
		this.loans = loans;
		this.rates = rates;
		this.money = money;
		this.currentUser = currentUser;
		this.clock = clock;
	}

	/** 交易的計算結果（新增、修改、試算共用）。 */
	public record Priced(Stock stock, LocalDate date, Long accountId, long shares, BigDecimal price, BigDecimal fee,
			BigDecimal tax, BigDecimal amount, Map<Long, BigDecimal> loanAllocations) {
	}

	// ---------- 新增、修改、作廢 ----------

	/** 新增交易。買進與賣出自動記一筆交割戶的現金異動。 */
	@Transactional
	public Trade create(TradeForm form) {
		if (form.type() == TradeType.SPLIT) {
			throw new TradeValidationException(SPLIT_ONLY);
		}
		if (form.type() == TradeType.REVERSE_SPLIT) {
			throw new TradeValidationException("反分割請用「分割／反分割」記錄");
		}
		if (form.type() == TradeType.CAPITAL_REDUCTION) {
			throw new TradeValidationException("減資請用「減資」記錄");
		}
		return save(form);
	}

	/** 股票分割只能從「股票分割」記（{@link StockSplitService}），擔保股數才會一起改（DR-058）。 */
	static final String SPLIT_ONLY = "股票分割請用「股票分割」記錄";

	/**
	 * 公司事件（分割、反分割、減資）：只給 {@link StockSplitService}、減資的 Service 用（同一個交易裡接著改擔保股數）。
	 * 減資的 price 是每股退還現金、amount 是呼叫端算好的退款（DR-105）。
	 */
	Trade createCorporateAction(TradeForm form) {
		return save(form);
	}

	private Trade save(TradeForm form) {
		Long userId = currentUser.id();
		Priced p = priceNew(form);
		Trade trade = trades.saveAndFlush(newTrade(userId, form.type(), p));
		saveAllocations(trade, p.loanAllocations());
		checkConsistency(trade, p.loanAllocations().keySet());
		if (form.type() == TradeType.BUY || form.type() == TradeType.SELL
				|| (form.type() == TradeType.CAPITAL_REDUCTION && trade.getAmount().signum() > 0)) {
			movements.saveAndFlush(CashMovement.ofTrade(trade, cashType(trade.getType()), p.stock().getName(),
					LocalDateTime.now(clock)));
		}
		return trade;
	}

	/**
	 * 只檢查、不存（引導的「預覽」，設計文件 2026-10-25-onboarding 7a-1）：和 {@link #create} 用同一段檢查
	 * （{@link #priceNew}、{@link #checkConsistency(Trade, Set, List, Supplier)}），訊息一模一樣。
	 * create 是存了再檢查整體（期初持股要最早、賣出不超過持有、借款出的錢不超過尚未投入）；這裡不寫資料庫，
	 * 而是把還沒存的這筆加進交易清單和投資組合的計算裡，檢查同樣的規則。
	 */
	@Transactional(readOnly = true)
	public void validate(TradeForm form) {
		Long userId = currentUser.id();
		Priced p = priceNew(form);
		Trade candidate = newTrade(userId, form.type(), p);
		List<Trade> active = new ArrayList<>(trades.findByUserIdAndVoidedFalse(userId));
		active.add(candidate);
		// 還沒有 id：當成最新的一筆（同一天排在已存的交易之後，和存好後的順序一樣）
		TradeEvent event = new TradeEvent(Long.MAX_VALUE, candidate.getType(), candidate.getTradeDate(),
				candidate.getStockId(), candidate.getShares(), candidate.getAmount(), p.loanAllocations());
		checkConsistency(candidate, p.loanAllocations().keySet(), active, () -> portfolioReader.read(userId, event));
	}

	/** 新增前的檢查與計算：create、validate、quote 共用。 */
	private Priced priceNew(TradeForm form) {
		if (form.type() == null) {
			throw new TradeValidationException("請選擇交易類型");
		}
		Priced p = price(form.type(), form, null);
		checkNoLaterSplit(currentUser.id(), p.stock(), p.date(), null);
		return p;
	}

	/**
	 * 分割、反分割、減資存的是「增減的股數」（DR-058、DR-105），不是比例：在事件日以前新增、修改、作廢交易，事件不會
	 * 跟著重算，持股和擔保股數就錯了。所以擋下來，請使用者先作廢那筆、改好交易再重新記（DR-088）。公司事件本身也一樣：
	 * 後面還有公司事件時，不能在前面補記或作廢。同一天依 id 排序：比事件先記的交易（tradeId 較小）算在事件裡，也擋下；
	 * 新記的（tradeId 是 null）排在事件之後，不受影響（code review 2026-12-19 I-4）。
	 */
	private void checkNoLaterSplit(Long userId, Stock stock, LocalDate date, Long tradeId) {
		trades.findByUserIdAndVoidedFalse(userId).stream()
			.filter(t -> t.getType().isCorporateAction() && t.getStockId().equals(stock.getId())
					&& !t.getId().equals(tradeId)
					&& (t.getTradeDate().isAfter(date)
							|| (tradeId != null && t.getTradeDate().equals(date) && t.getId() > tradeId)))
			.min(Comparator.comparing(Trade::getTradeDate))
			.ifPresent(later -> {
				String label = later.getType().label();
				throw new TradeValidationException(stock.getCode() + " 在 " + later.getTradeDate() + " 有" + label + "，"
						+ label + "以前的交易要先到股票頁作廢那筆" + label + "，記好或改好以後再重新記" + label);
			});
	}

	private Trade newTrade(Long userId, TradeType type, Priced p) {
		return Trade.create(userId, type, p.date(), p.stock().getId(), p.accountId(), p.shares(), p.price(), p.fee(),
				p.tax(), p.amount(), LocalDateTime.now(clock));
	}

	/** 修改交易（類型與股票不能改）：每個改到的欄位寫修改紀錄，自動記的現金異動跟著改。 */
	@Transactional
	public Trade edit(Long id, TradeForm form, String reason) {
		Long userId = currentUser.id();
		Trade trade = findMineForEdit(id);
		if (trade.getType().isCorporateAction()) {
			throw new TradeValidationException(trade.getType().label() + "不能修改；記錯了請作廢後重新記一筆");
		}
		Priced p = priceEdit(trade, form);
		String clean = cleanReason(reason);
		Map<String, String> before = snapshot(trade, allocationText(userId, trade.getId()));
		boolean feesChanged = !sameAmount(p.fee(), trade.getFee()) || !sameAmount(p.tax(), trade.getTax())
				|| !sameAmount(p.amount(), trade.getAmount());
		trade.change(p.date(), p.accountId(), p.shares(), p.price(), p.fee(), p.tax(), p.amount());
		if (feesChanged) {
			// 對過的依據只對當時的金額成立；照對帳單改的會在 confirmTradeActual 再標回來（DR-092）
			trade.clearActual();
		}
		trades.flush();
		allocations.deleteForTrade(userId, trade.getId());
		saveAllocations(trade, p.loanAllocations());
		Map<String, String> after = snapshot(trade, allocationText(userId, trade.getId()));
		LocalDateTime now = LocalDateTime.now(clock);
		before.forEach((field, old) -> {
			if (!Objects.equals(old, after.get(field))) {
				revisions.save(TradeRevision.of(trade.getId(), userId, now, TradeRevision.EDIT, field, old,
						after.get(field), clean));
			}
		});
		checkConsistency(trade, p.loanAllocations().keySet());
		movements.findByUserIdAndTradeIdAndVoidedFalse(userId, trade.getId())
			.ifPresent(m -> cashMovements.followTrade(m.getId(), trade, clean));
		return trade;
	}

	/**
	 * 修改前的檢查與計算：edit、validateEdit、quoteEdit 共用。類型與股票不能改；
	 * 改了股數或價格，但手續費、證交稅、實際入帳還是舊的數字（表單帶入的）→ 視為沒填，依新的股數與價格重算。
	 */
	private Priced priceEdit(Trade trade, TradeForm form) {
		if (form.type() != null && form.type() != trade.getType()) {
			throw new TradeValidationException("交易類型不能改；請作廢後重新記一筆");
		}
		Stock stock = stocks.findById(trade.getStockId()).orElseThrow();
		if (form.stockCode() != null && !form.stockCode().equals(stock.getCode())) {
			throw new TradeValidationException("股票不能改；請作廢後重新記一筆");
		}
		boolean repriced = !Objects.equals(form.shares(), trade.getShares())
				|| !sameAmount(form.price(), trade.getPrice());
		TradeForm withStock = new TradeForm(trade.getType(), form.date(), stock.getCode(), form.accountId(),
				form.shares(), form.price(), staleOrSubmitted(repriced, form.fee(), trade.getFee()),
				staleOrSubmitted(repriced, form.tax(), trade.getTax()),
				trade.getType() == TradeType.SELL ? staleOrSubmitted(repriced, form.amount(), trade.getAmount()) : null,
				form.allocations());
		Priced p = price(trade.getType(), withStock, trade.getId());
		LocalDate earlier = p.date().isBefore(trade.getTradeDate()) ? p.date() : trade.getTradeDate();
		checkNoLaterSplit(trade.getUserId(), stock, earlier, trade.getId());
		return p;
	}

	/**
	 * 修改前只檢查、不存（引導修改已儲存股票的「預覽」，設計文件 2026-10-25-onboarding 4、7a-1）：和 {@link #edit}
	 * 用同一段計算（{@link #priceEdit}）與整體一致的規則，訊息一模一樣。不寫資料庫，而是在交易清單和投資組合的計算裡
	 * 把這筆換成修改後的內容來檢查。
	 */
	@Transactional(readOnly = true)
	public void validateEdit(Long id, TradeForm form) {
		Long userId = currentUser.id();
		Trade trade = findMineActive(id);
		Priced p = priceEdit(trade, form);
		Trade candidate = newTrade(userId, trade.getType(), p);
		List<Trade> active = new ArrayList<>(trades.findByUserIdAndVoidedFalse(userId).stream()
			.filter(t -> !t.getId().equals(id))
			.toList());
		active.add(candidate);
		// 用同一個 id：投資組合計算時取代資料庫裡的這一筆
		TradeEvent event = new TradeEvent(trade.getId(), trade.getType(), candidate.getTradeDate(),
				candidate.getStockId(), candidate.getShares(), candidate.getAmount(), p.loanAllocations());
		checkConsistency(candidate, p.loanAllocations().keySet(), active, () -> portfolioReader.read(userId, event));
	}

	/** 修改的試算：依修改後的輸入算出手續費、總成本（和 edit 的計算一樣）。 */
	@Transactional(readOnly = true)
	public Priced quoteEdit(Long id, TradeForm form) {
		return priceEdit(findMineActive(id), form);
	}

	/** 目前登入者沒作廢的交易，依 id 由舊到新。 */
	@Transactional(readOnly = true)
	public List<Trade> listMine() {
		return trades.findByUserIdAndVoidedFalse(currentUser.id()).stream()
			.sorted(Comparator.comparing(Trade::getId))
			.toList();
	}

	/** 自己的、沒作廢的交易（只讀、不鎖）。 */
	private Trade findMineActive(Long id) {
		Trade t = find(id);
		if (t.isVoided()) {
			throw new TradeValidationException("這筆交易已經作廢");
		}
		return t;
	}

	/**
	 * 作廢交易：連同自動記的現金異動一起作廢（不硬刪除）。作廢反分割、減資時，記錄時縮小的擔保股數照
	 * 「事件前持股 ÷ 事件後持股」乘回去（捨去，不會超過持股；DR-107），結果帶擔保前後給畫面提醒確認。
	 */
	@Transactional
	public VoidResult voidTrade(Long id, String reason) {
		Long userId = currentUser.id();
		Trade trade = findMineForEdit(id);
		checkNoLaterSplit(userId, stocks.findById(trade.getStockId()).orElseThrow(), trade.getTradeDate(), trade.getId());
		String clean = cleanReason(reason);
		revisions.save(TradeRevision.of(trade.getId(), userId, LocalDateTime.now(clock), TradeRevision.VOID, "voided",
				"false", "true", clean));
		VoidResult result = trade.getType() == TradeType.REVERSE_SPLIT || trade.getType() == TradeType.CAPITAL_REDUCTION
				? restoreCollateral(userId, trade)
				: VoidResult.NO_COLLATERAL;
		trade.markVoided();
		trades.flush();
		movements.findByUserIdAndTradeIdAndVoidedFalse(userId, trade.getId())
			.ifPresent(m -> cashMovements.voidForTrade(m.getId(), clean));
		checkConsistency(trade, Set.of());
		return result;
	}

	/**
	 * 作廢反分割、減資前：事件前的持股（同一檔、比事件早，或同一天比事件先記的）與事件後的持股算出比例，
	 * 擔保股數乘回去、無條件捨去。記錄時擔保是持股的一部分，乘回去也不會超過事件前的持股。
	 */
	private VoidResult restoreCollateral(Long userId, Trade event) {
		List<PledgeCollateral> mine = collaterals.findByUserId(userId).stream()
			.filter(c -> c.getStockId().equals(event.getStockId()))
			.toList();
		long before = mine.stream().mapToLong(PledgeCollateral::getShares).sum();
		if (mine.isEmpty()) {
			return VoidResult.NO_COLLATERAL;
		}
		long heldBefore = 0;
		for (Trade t : trades.findByUserIdAndVoidedFalse(userId)) {
			if (t.getStockId().equals(event.getStockId()) && (t.getTradeDate().isBefore(event.getTradeDate())
					|| (t.getTradeDate().equals(event.getTradeDate()) && t.getId() < event.getId()))) {
				heldBefore += t.getType().signedShares(t.getShares());
			}
		}
		long heldAfter = heldBefore - event.getShares();
		if (heldAfter <= 0) {
			return new VoidResult(before, before);
		}
		for (PledgeCollateral c : mine) {
			c.setShares(Math.multiplyExact(c.getShares(), heldBefore) / heldAfter);
		}
		return new VoidResult(before, mine.stream().mapToLong(PledgeCollateral::getShares).sum());
	}

	/** 配息入帳：記一筆「配息」現金異動（實際入帳金額與二代健保扣繳額）。 */
	@Transactional
	public CashMovement recordDividend(DividendForm form) {
		Long userId = currentUser.id();
		checkDate(form.date());
		Stock stock = findStock(form.stockCode());
		Long accountId = findMyAccount(form.accountId()).getId();
		checkNotBeforeOpening(accountId, form.date());
		checkWhole(form.amount(), "實際入帳金額", true);
		BigDecimal nhi = form.nhi() == null ? BigDecimal.ZERO : form.nhi();
		checkWhole(nhi, "二代健保", false);
		CashMovement m = CashMovement.ofDividend(userId, form.date(), accountId, stock.getId(), form.amount(), nhi,
				stock.getName(), LocalDateTime.now(clock));
		// 記的時候就填了和系統算不一樣的金額：表單寫「照存摺填實際入帳」，所以就是照存摺的實際金額（DR-092）
		systemDividend(m, activeTradeEvents(userId), dividends.findByStockIdInOrderByExDateDesc(Set.of(stock.getId())))
			.filter(system -> system.compareTo(form.amount()) != 0)
			.ifPresent(system -> m.confirmActual(form.amount(), ActualBasis.PASSBOOK));
		return movements.saveAndFlush(m);
	}

	/** 試算：依目前輸入算出手續費、證交稅、總成本或預估入帳（表單上的「試算」按鈕）。 */
	@Transactional(readOnly = true)
	public Priced quote(TradeForm form) {
		return priceNew(form);
	}

	// ---------- 查詢 ----------

	@Transactional(readOnly = true)
	public Trade find(Long id) {
		return trades.findByIdAndUserId(id, currentUser.id()).orElseThrow(() -> new NotFoundException("找不到這筆交易"));
	}

	/** 修改表單的預設值。 */
	@Transactional(readOnly = true)
	public TradeForm form(Long id) {
		Trade t = find(id);
		Stock stock = stocks.findById(t.getStockId()).orElseThrow();
		List<AllocationLine> lines = allocations.findByUserIdAndTradeId(currentUser.id(), t.getId()).stream()
			.map(a -> new AllocationLine(a.getLoanId(), whole(a.getAmount())))
			.toList();
		BigDecimal price = t.getType() == TradeType.OPENING
				? t.getAmount().divide(BigDecimal.valueOf(t.getShares()), 4, RoundingMode.HALF_UP)
				: t.getPrice();
		return new TradeForm(t.getType(), t.getTradeDate(), stock.getCode(), t.getAccountId(), t.getShares(),
				price == null ? null : trim(price), wholeOrNull(t.getFee()), wholeOrNull(t.getTax()),
				t.getType() == TradeType.SELL ? whole(t.getAmount()) : null, lines);
	}

	/** 目前登入者的投資組合（資金來源頁、總覽也用）。 */
	@Transactional(readOnly = true)
	public Portfolio portfolio() {
		return portfolioOf(currentUser.id());
	}

	/** 股票頁（spec 第 3 節第 3 頁）。 */
	@Transactional(readOnly = true)
	public StocksView view() {
		Long userId = currentUser.id();
		LocalDate today = today();
		List<Trade> all = trades.findByUserIdOrderByTradeDateDescIdDesc(userId);
		Portfolio portfolio = portfolioOf(userId);
		Set<Long> stockIds = new HashSet<>(portfolio.positions().keySet());
		all.forEach(t -> stockIds.add(t.getStockId()));
		Map<Long, Stock> stockById = stocks.findByIdIn(new ArrayList<>(stockIds)).stream()
			.collect(Collectors.toMap(Stock::getId, s -> s));
		Map<Long, BigDecimal> latest = latestPrices(stockIds, today);
		Map<Long, List<Dividend>> notices = stockIds.isEmpty() ? Map.of()
				: dividends.findByStockIdInOrderByExDateDesc(stockIds).stream()
					.collect(Collectors.groupingBy(Dividend::getStockId, LinkedHashMap::new, Collectors.toList()));
		Map<Long, String> loanNames = loans.findByUserIdAndVoidedFalseOrderByIdAsc(userId).stream()
			.collect(Collectors.toMap(Loan::getId, Loan::getName));

		Map<Long, Long> pledgedByStock = pledgeStatus.pledgedSharesByStock();
		List<TradeEvent> events = activeTradeEvents(userId);
		// 年化報酬率 XIRR 用的現金流（DR-100）：每一檔的交易與配息入帳
		Map<Long, List<TradeEvent>> eventsByStock = events.stream().collect(Collectors.groupingBy(TradeEvent::stockId));
		Map<Long, List<DividendIncome>> incomeByStock = movements
			.findByUserIdAndTypeAndVoidedFalse(userId, CashMovementType.DIVIDEND)
			.stream()
			.filter(m -> m.getStockId() != null)
			.map(m -> new DividendIncome(m.getMovementDate(), m.getStockId(), m.getAmount()))
			.collect(Collectors.groupingBy(DividendIncome::stockId));
		List<HoldingRow> holdings = new ArrayList<>();
		BigDecimal marketValue = BigDecimal.ZERO;
		BigDecimal pricedCost = BigDecimal.ZERO;
		BigDecimal cost = BigDecimal.ZERO;
		BigDecimal dividendTotal = BigDecimal.ZERO;
		BigDecimal annualTotal = null;
		for (Position pos : portfolio.positions().values()) {
			dividendTotal = dividendTotal.add(pos.dividends());
			if (pos.shares() == 0) {
				continue;
			}
			Stock stock = stockById.get(pos.stockId());
			BigDecimal price = latest.get(pos.stockId());
			BigDecimal mv = price == null ? null : StockMetricsCalculator.marketValue(pos.shares(), price);
			List<Dividend> stockNotices = notices.getOrDefault(pos.stockId(), List.of());
			DividendOutlook outlook = outlook(stock, stockNotices, events, today, pos.shares());
			Integer times = outlook.manualTimes() ? outlook.manualSetting() : outlook.systemTimes();
			BigDecimal annual = annualDividend(stockNotices, times, pos.shares());
			cost = cost.add(pos.cost());
			if (mv != null) {
				marketValue = marketValue.add(mv);
				pricedCost = pricedCost.add(pos.cost());
			}
			if (annual != null) {
				annualTotal = annualTotal == null ? annual : annualTotal.add(annual);
			}
			holdings.add(new HoldingRow(pos.stockId(), stock.getCode(), stock.getName(), pos.shares(),
					pos.averageCost().setScale(2, RoundingMode.HALF_UP), whole(pos.cost()), price,
					mv == null ? null : whole(mv), mv == null ? null : whole(mv.subtract(pos.cost())),
					mv == null ? null : StockMetricsCalculator.returnPercent(mv, pos.cost()).orElse(null),
					mv == null ? null
							: StockMetricsCalculator.totalReturnPercent(mv, pos.dividends(), pos.cost()).orElse(null),
					whole(pos.dividends()), annual, times, sourcesLabel(pos, loanNames),
					pledgedByStock.getOrDefault(pos.stockId(), 0L),
					stock.getMarket() == StockMarket.TPEX ? StockMarket.TPEX.label() : null, outlook,
					mv == null ? AnnualizedReturn.UNAVAILABLE
							: annualized(eventsByStock.getOrDefault(pos.stockId(), List.of()),
									incomeByStock.getOrDefault(pos.stockId(), List.of()), mv, today)));
		}
		holdings.sort(Comparator.comparing((HoldingRow h) -> h.marketValue() == null ? h.cost() : h.marketValue())
			.reversed());
		BigDecimal unrealized = marketValue.subtract(pricedCost);
		return new StocksView(whole(marketValue), whole(cost), whole(unrealized),
				StockMetricsCalculator.returnPercent(marketValue, pricedCost).orElse(null), whole(dividendTotal),
				annualTotal, prices.findLatestTradeDate().orElse(null), stocks.count() == 0, holdings,
				recentSales(all, portfolio, stockById), tradeRows(userId, all, stockById),
				suggestions(userId, portfolio, today), currentUser.isAdmin(), noticeService.stockNotices(),
				totalAnnualized(portfolio, eventsByStock, incomeByStock, latest, today));
	}

	/** 一檔股票的年化報酬率（DR-100）。 */
	private static AnnualizedReturn annualized(List<TradeEvent> events, List<DividendIncome> income,
			BigDecimal marketValue, LocalDate today) {
		XirrCalculator.Result r = XirrCalculator
			.compute(XirrCalculator.investmentFlows(events, income, marketValue, today), today);
		return new AnnualizedReturn(r.status(), r.percent(), openingSince(events));
	}

	/**
	 * 股票整體的年化報酬率（DR-100）：所有股票（含已賣光的）的現金流合起來；
	 * 目前持有但沒有股價的那一檔整檔不算（和報酬率只算有股價的成本同一個做法）。
	 */
	private static AnnualizedReturn totalAnnualized(Portfolio portfolio, Map<Long, List<TradeEvent>> eventsByStock,
			Map<Long, List<DividendIncome>> incomeByStock, Map<Long, BigDecimal> latest, LocalDate today) {
		List<XirrCalculator.Flow> flows = new ArrayList<>();
		List<TradeEvent> included = new ArrayList<>();
		for (Map.Entry<Long, List<TradeEvent>> e : eventsByStock.entrySet()) {
			Position pos = portfolio.positions().get(e.getKey());
			long shares = pos == null ? 0 : pos.shares();
			BigDecimal price = latest.get(e.getKey());
			if (shares > 0 && price == null) {
				continue;
			}
			BigDecimal mv = shares > 0 ? StockMetricsCalculator.marketValue(shares, price) : BigDecimal.ZERO;
			flows.addAll(XirrCalculator.investmentFlows(e.getValue(), incomeByStock.getOrDefault(e.getKey(), List.of()),
					mv, today));
			included.addAll(e.getValue());
		}
		XirrCalculator.Result r = XirrCalculator.compute(flows, today);
		return new AnnualizedReturn(r.status(), r.percent(), openingSince(included));
	}

	/** 最早的期初持股日；沒有期初持股為 null。 */
	private static LocalDate openingSince(List<TradeEvent> events) {
		return events.stream()
			.filter(e -> e.type() == TradeType.OPENING)
			.map(TradeEvent::date)
			.min(Comparator.naturalOrder())
			.orElse(null);
	}

	public LocalDate today() {
		return LocalDate.now(clock);
	}

	// ---------- 計算 ----------

	/** 檢查輸入並算出手續費、證交稅、總成本或入帳金額。selfId 是修改中的那筆（新增時為 null）。 */
	private Priced price(TradeType type, TradeForm form, Long selfId) {
		checkDate(form.date());
		Stock stock = findStock(form.stockCode());
		if (form.shares() == null || form.shares() <= 0 || form.shares() > MAX_SHARES) {
			throw new TradeValidationException("請輸入股數（正整數）");
		}
		long shares = form.shares();
		boolean cash = type == TradeType.BUY || type == TradeType.SELL;
		Long accountId = null;
		if (cash) {
			accountId = findMyAccount(form.accountId()).getId();
			// 買賣照真實日期記；早於帳戶初始現金餘額日期的不影響餘額（DR-047），所以不檢查帳戶起點
		}
		else if (form.accountId() != null
				&& (type == TradeType.STOCK_DIVIDEND || type == TradeType.SPLIT || type == TradeType.REVERSE_SPLIT)) {
			throw new TradeValidationException(type.label() + "不用選帳戶");
		}
		Map<Long, BigDecimal> loanAllocations = allocationsOf(type, form.allocations());
		BigDecimal price = null;
		BigDecimal fee = null;
		BigDecimal tax = null;
		BigDecimal amount;
		switch (type) {
			case OPENING -> {
				price = checkPrice(form.price(), "請輸入平均成本");
				amount = price.multiply(BigDecimal.valueOf(shares)).setScale(0, RoundingMode.HALF_UP);
			}
			case BUY -> {
				price = checkPrice(form.price(), "請輸入成交價");
				BigDecimal tradeAmount = FeeCalculator.tradeAmount(shares, price);
				FeeCalculator.Rates r = feeRates(stock, form.date());
				fee = form.fee() == null ? FeeCalculator.fee(tradeAmount, shares, r) : checkWhole(form.fee(), "手續費", false);
				amount = tradeAmount.add(fee);
			}
			case SELL -> {
				price = checkPrice(form.price(), "請輸入成交價");
				BigDecimal tradeAmount = FeeCalculator.tradeAmount(shares, price);
				FeeCalculator.Rates r = feeRates(stock, form.date());
				fee = form.fee() == null ? FeeCalculator.fee(tradeAmount, shares, r) : checkWhole(form.fee(), "手續費", false);
				tax = form.tax() == null ? FeeCalculator.tax(tradeAmount, r) : checkWhole(form.tax(), "證交稅", false);
				amount = form.amount() == null ? FeeCalculator.sellProceeds(tradeAmount, fee, tax)
						: checkWhole(form.amount(), "實際入帳金額", true);
				if (amount.signum() <= 0) {
					throw new TradeValidationException("實際入帳金額要大於 0");
				}
			}
			case STOCK_DIVIDEND, SPLIT, REVERSE_SPLIT -> amount = BigDecimal.ZERO;
			case CAPITAL_REDUCTION -> {
				// 每股退還現金與退款由減資的 Service 算好（DR-105）；退款 0 就不留帳戶
				price = form.price() == null || form.price().signum() < 0 ? null : form.price();
				amount = form.amount() == null || form.amount().signum() < 0 ? null : form.amount();
				if (price == null || amount == null) {
					throw new TradeValidationException("每股退還現金要是 0 以上");
				}
				accountId = amount.signum() > 0 ? findMyAccount(form.accountId()).getId() : null;
			}
			default -> throw new TradeValidationException("請選擇交易類型");
		}
		BigDecimal loanTotal = loanAllocations.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
		if (loanTotal.compareTo(amount) > 0) {
			throw new TradeValidationException("資金來源加總不能超過總成本 " + money.plain(amount) + " 元");
		}
		return new Priced(stock, form.date(), accountId, shares, price, fee, tax, amount, loanAllocations);
	}

	/** 交易日適用的手續費率、折扣、最低手續費、證交稅率（spec 4.5；個人費率沒設定時用預設）。 */
	private FeeCalculator.Rates feeRates(Stock stock, LocalDate date) {
		return new FeeCalculator.Rates(
				rates.findEffective(RateKind.BROKERAGE_FEE_RATE, date).orElse(new BigDecimal("0.001425")),
				rates.findEffective(RateKind.BROKERAGE_DISCOUNT, date).orElse(DEFAULT_DISCOUNT),
				rates.findEffective(RateKind.MIN_FEE_BOARD_LOT, date).orElse(DEFAULT_MIN_FEE_BOARD),
				rates.findEffective(RateKind.MIN_FEE_ODD_LOT, date).orElse(DEFAULT_MIN_FEE_ODD),
				rates.findEffective(stock.getKind().taxRateKind(), date).orElse(BigDecimal.ZERO));
	}

	/**
	 * 寫入後檢查整體一致：期初持股每檔一筆而且最早、賣出不超過持有、借款出的錢不超過尚未投入。
	 * 在同一個交易裡丟出例外時，整筆退回。
	 */
	private void checkConsistency(Trade trade, Set<Long> loanIds) {
		Long userId = currentUser.id();
		checkConsistency(trade, loanIds, trades.findByUserIdAndVoidedFalse(userId), () -> portfolioOf(userId));
	}

	/**
	 * 整體一致的規則本身：active 是包含這筆在內的所有沒作廢交易，portfolio 算出包含這筆的投資組合。
	 * 存檔後檢查（讀資料庫）與只檢查不存（{@link #validate}，把還沒存的這筆加進去）共用這一段。
	 */
	private void checkConsistency(Trade trade, Set<Long> loanIds, List<Trade> active,
			Supplier<Portfolio> portfolioOf) {
		Long userId = currentUser.id();
		// 期初持股記的是過去的狀態：同一檔可以有好幾筆、日期也可以晚於買進（例如分批質押，DR-055），
		// 照日期當成不扣錢的買進算；只檢查算出來的持股（賣出不超過、擔保不超過）。
		Portfolio portfolio;
		try {
			portfolio = portfolioOf.get();
		}
		catch (IllegalArgumentException ex) {
			throw new TradeValidationException(trade.getType() == TradeType.SELL ? OVERSOLD : "這樣之後的賣出會超過持有股數");
		}
		// 反分割、減資會減少持股：擔保股數由呼叫端照比例縮小後再用 checkCollateralNow 檢查（DR-105）
		if (trade.getType() != TradeType.REVERSE_SPLIT && trade.getType() != TradeType.CAPITAL_REDUCTION) {
			checkCollateral(portfolio, trade.getStockId());
		}
		for (Long loanId : loanIds) {
			BigDecimal undeployed = portfolio.loans().get(loanId).lowestUndeployed();
			if (undeployed.signum() < 0) {
				Loan loan = loans.findByIdAndUserId(loanId, userId).orElseThrow();
				// 最常見的原因是日期：借款起算日以前，系統裡還沒有這筆借款的錢
				if (trade.getTradeDate().isBefore(loan.getStartDate())) {
					throw new TradeValidationException("交易日 " + trade.getTradeDate() + " 早於「" + loan.getName() + "」的起算日 "
							+ loan.getStartDate() + "；起算日以前系統裡還沒有這筆借款的錢");
				}
				throw new TradeValidationException("「" + loan.getName() + "」出的錢超過它的尚未投入（差 "
						+ money.plain(undeployed.negate()) + " 元）");
			}
		}
	}

	/** 分割用：這檔股票、某一天（含當天的交易）的持股。日期與代號照一般交易的規則檢查（DR-058）。 */
	record HeldOn(Stock stock, long shares) {
	}

	HeldOn heldOn(String stockCode, LocalDate date) {
		checkDate(date);
		Stock stock = findStock(stockCode);
		long shares = 0;
		for (Trade t : trades.findByUserIdAndVoidedFalse(currentUser.id())) {
			if (!t.getStockId().equals(stock.getId()) || t.getTradeDate().isAfter(date)) {
				continue;
			}
			shares += t.getType().signedShares(t.getShares());
		}
		return new HeldOn(stock, shares);
	}

	/** 分割改完擔保股數後再檢查一次：擔保合計不能超過持股（和賣出、作廢同一個規則）。 */
	void checkCollateralNow(Long stockId, String message) {
		if (pledgeStatus.excess(portfolio(), stockId).isPresent()) {
			throw new TradeValidationException(message);
		}
	}

	/** 擔保超過持股時訊息最後的修改方式（引導裡作廢股票也用這句，DR-063）。 */
	static final String COLLATERAL_FIX_HINT = "請先到資金來源頁調整擔保股數";

	/** 質押中的擔保股數合計不能超過持股（賣出或改股數後；spec 5.5）。已還清、已作廢的質押不算（PledgeStatusService）。 */
	private void checkCollateral(Portfolio portfolio, Long stockId) {
		pledgeStatus.excess(portfolio, stockId).ifPresent(e -> {
			throw new TradeValidationException("這檔有 " + money.plain(BigDecimal.valueOf(e.pledged()))
					+ " 股設定為質押擔保，這樣持股只剩 " + money.plain(BigDecimal.valueOf(e.held())) + " 股；" + COLLATERAL_FIX_HINT);
		});
	}

	/** 讀出目前登入者的所有交易、配息、借款流量，算出投資組合。 */
	private Portfolio portfolioOf(Long userId) {
		return portfolioReader.read(userId);
	}

	/** 每筆借款的買進紀錄（借款 id → 用到它的期初持股與買進，新的在前；作廢的不列）。 */
	@Transactional(readOnly = true)
	public Map<Long, List<LoanPurchaseLine>> purchasesByLoan() {
		Long userId = currentUser.id();
		Map<Long, Trade> active = trades.findByUserIdAndVoidedFalse(userId).stream()
			.collect(Collectors.toMap(Trade::getId, t -> t));
		List<SourceAllocation> used = allocations.findByUserId(userId).stream()
			.filter(a -> active.containsKey(a.getTradeId()))
			.toList();
		if (used.isEmpty()) {
			return Map.of();
		}
		Map<Long, Stock> stockById = stocks
			.findByIdIn(used.stream().map(a -> active.get(a.getTradeId()).getStockId()).distinct().toList())
			.stream()
			.collect(Collectors.toMap(Stock::getId, s -> s));
		Comparator<LoanPurchaseLine> newestFirst = Comparator.comparing(LoanPurchaseLine::date)
			.thenComparing(LoanPurchaseLine::tradeId)
			.reversed();
		return used.stream().collect(Collectors.groupingBy(SourceAllocation::getLoanId, Collectors.collectingAndThen(
				Collectors.mapping(a -> {
					Trade t = active.get(a.getTradeId());
					Stock s = stockById.get(t.getStockId());
					return new LoanPurchaseLine(t.getId(), t.getTradeDate(), s.getCode(), s.getCode() + " " + s.getName(),
							t.getShares(), t.getPrice() == null ? null : trim(t.getPrice()), whole(a.getAmount()));
				}, Collectors.toList()), list -> list.stream().sorted(newestFirst).toList())));
	}

	/** 一檔持股的價值（總資產與資產配置排行用）。 */
	/**
	 * @param shares 目前持股（新增股票質押時勾選擔保持股用）
	 * @param price  最新收盤價；沒有股價為 null
	 */
	public record HoldingValue(Long stockId, String code, String label, BigDecimal value, boolean priced, long shares,
			BigDecimal price) {
	}

	/** 目前持股的價值：有股價用市值，還沒有股價用成本（整數元）。 */
	@Transactional(readOnly = true)
	public List<HoldingValue> holdingValues() {
		Portfolio portfolio = portfolio();
		List<Position> held = portfolio.positions().values().stream().filter(p -> p.shares() > 0).toList();
		if (held.isEmpty()) {
			return List.of();
		}
		List<Long> ids = held.stream().map(Position::stockId).toList();
		Map<Long, Stock> stockById = stocks.findByIdIn(ids).stream().collect(Collectors.toMap(Stock::getId, s -> s));
		Map<Long, BigDecimal> latest = latestPrices(ids);
		return held.stream().map(pos -> {
			Stock s = stockById.get(pos.stockId());
			BigDecimal price = latest.get(pos.stockId());
			BigDecimal value = price == null ? pos.cost() : StockMetricsCalculator.marketValue(pos.shares(), price);
			return new HoldingValue(pos.stockId(), s.getCode(), s.getCode() + " " + s.getName(), whole(value), price != null,
					pos.shares(), price);
		}).toList();
	}

	/**
	 * 某個月的股價漲跌與賣出損益（spec 4.3）。某一天還沒有收盤價時用那天以前最新的；系統開始抓股價以前的日子，
	 * 用之後最早的股價（等於當作那段期間沒漲跌，不會把開始用系統前累積的漲幅算成這個月的變動）。
	 */
	@Transactional(readOnly = true)
	public MonthlyStockChange monthlyChange(YearMonth month) {
		LocalDate today = today();
		LocalDate end = month.atEndOfMonth().isAfter(today) ? today : month.atEndOfMonth();
		List<TradeEvent> events = trades.findByUserIdAndVoidedFalse(currentUser.id()).stream()
			.map(t -> new TradeEvent(t.getId(), t.getType(), t.getTradeDate(), t.getStockId(), t.getShares(),
					t.getAmount(), Map.of()))
			.toList();
		Set<Long> ids = events.stream().map(TradeEvent::stockId).collect(Collectors.toSet());
		Map<LocalDate, Map<Long, BigDecimal>> cache = new HashMap<>();
		return MonthlyStockChangeCalculator.compute(events, month, end, (stockId, day) -> Optional
			.ofNullable(cache.computeIfAbsent(day, d -> pricesOn(ids, d)).get(stockId)));
	}

	private Map<Long, BigDecimal> pricesOn(Set<Long> ids, LocalDate day) {
		if (ids.isEmpty()) {
			return Map.of();
		}
		Map<Long, BigDecimal> result = new HashMap<>(latestPrices(ids, day));
		Set<Long> missing = ids.stream().filter(id -> !result.containsKey(id)).collect(Collectors.toSet());
		if (!missing.isEmpty()) {
			prices.findEarliestAfter(missing, day).forEach(p -> result.putIfAbsent(p.getStockId(), p.getClosePrice()));
		}
		return result;
	}

	/** 各股票今天以前最新的收盤價（沒有股價的不在 Map 裡）。共用資料，不分使用者。 */
	@Transactional(readOnly = true)
	public Map<Long, BigDecimal> latestPrices(Collection<Long> stockIds) {
		return latestPrices(stockIds, today());
	}

	/** 沒作廢的交易裡有沒有用到這筆借款當資金來源（借款作廢前檢查）。 */
	@Transactional(readOnly = true)
	public boolean loanInUse(Long loanId) {
		Long userId = currentUser.id();
		Set<Long> active = trades.findByUserIdAndVoidedFalse(userId).stream().map(Trade::getId)
			.collect(Collectors.toSet());
		return allocations.findByUserId(userId).stream()
			.anyMatch(a -> a.getLoanId().equals(loanId) && active.contains(a.getTradeId()));
	}

	/** 借款改了本金或日期之後：每筆借款出去買股票的錢都不能超過它借到的（尚未投入不能是負數）。 */
	@Transactional(readOnly = true)
	public void checkLoansCovered() {
		portfolioReader.uncoveredLoan(currentUser.id()).ifPresent(message -> {
			throw new TradeValidationException(message);
		});
	}

	/**
	 * 借款改小、不夠付已經用它買的股票時，要把哪幾筆交易裡這筆借款出的錢往下調（spec 4.8a-10、DR-051）：
	 * <ol>
	 * <li>從交易日最晚（同一天 id 最大）的開始往前，每調一筆（少掉目前的差額，最少到 0）就重算尚未投入的最低點；
	 * 一輪不夠就再一輪（同一筆可以再往下調），到不再小於 0 為止。</li>
	 * <li>還回去：從最早的那筆開始，在最低點不小於 0 的範圍內把調掉的錢盡量加回來，所以只調剛好需要的金額
	 * （例如兩筆買進中間有再動撥時，不會兩筆都調滿）。</li>
	 * </ol>
	 * 只算不存。這筆借款沒有不夠、或是這筆借款的交易全部調到 0 也補不回來時，回傳空的（由呼叫端照原本的規則擋下）。
	 */
	@Transactional(readOnly = true)
	public List<AllocationCut> shortfallAdjustments(Long loanId) {
		Long userId = currentUser.id();
		Map<Long, BigDecimal> adjusted = new HashMap<>();
		BigDecimal lowest = lowestUndeployed(userId, loanId, adjusted);
		if (lowest.signum() >= 0) {
			return List.of();
		}
		Map<Long, BigDecimal> used = allocations.findByUserId(userId).stream()
			.filter(a -> a.getLoanId().equals(loanId))
			.collect(Collectors.toMap(SourceAllocation::getTradeId, SourceAllocation::getAmount, BigDecimal::add));
		List<Trade> latestFirst = trades.findByUserIdAndVoidedFalse(userId).stream()
			.filter(t -> used.containsKey(t.getId()))
			.sorted(Comparator.comparing(Trade::getTradeDate).thenComparing(Trade::getId).reversed())
			.toList();
		Map<Long, Stock> stockById = latestFirst.isEmpty() ? Map.of()
				: stocks.findByIdIn(latestFirst.stream().map(Trade::getStockId).distinct().toList()).stream()
					.collect(Collectors.toMap(Stock::getId, s -> s));
		// 1. 往下調：最晚的先，一輪不夠再一輪；一整輪都沒得調（全部 0 了）還是不夠 → 補不回來
		boolean changed = true;
		while (lowest.signum() < 0 && changed) {
			changed = false;
			for (Trade t : latestFirst) {
				if (lowest.signum() >= 0) {
					break;
				}
				BigDecimal current = adjusted.getOrDefault(t.getId(), used.get(t.getId()));
				if (current.signum() <= 0) {
					continue;
				}
				adjusted.put(t.getId(), current.add(lowest).max(BigDecimal.ZERO));   // lowest 是負的：少掉差額，最少到 0
				lowest = lowestUndeployed(userId, loanId, adjusted);
				changed = true;
			}
		}
		if (lowest.signum() < 0) {
			return List.of();
		}
		// 2. 還回去：最早的先。把這筆加回到原本的金額時最低點是 L（< 0 表示超過了），能加回的就是原本調掉的再扣 |L|
		List<Trade> earliestFirst = latestFirst.reversed();
		for (Trade t : earliestFirst) {
			BigDecimal to = adjusted.get(t.getId());
			BigDecimal from = used.get(t.getId());
			if (to == null || to.compareTo(from) >= 0) {
				continue;
			}
			adjusted.put(t.getId(), from);
			BigDecimal full = lowestUndeployed(userId, loanId, adjusted);
			if (full.signum() >= 0) {
				continue;
			}
			BigDecimal giveBack = from.add(full).max(to);
			adjusted.put(t.getId(), giveBack);
			if (giveBack.compareTo(to) > 0 && lowestUndeployed(userId, loanId, adjusted).signum() < 0) {
				adjusted.put(t.getId(), to);   // 保險：照理不會發生
			}
		}
		List<AllocationCut> cuts = new ArrayList<>();
		for (Trade t : latestFirst) {
			BigDecimal from = used.get(t.getId());
			BigDecimal to = adjusted.get(t.getId());
			if (to != null && to.compareTo(from) < 0) {
				Stock s = stockById.get(t.getStockId());
				cuts.add(new AllocationCut(t.getId(), t.getTradeDate(), s.getCode() + " " + s.getName(), from, to));
			}
		}
		return cuts;
	}

	/**
	 * 照 {@link #shortfallAdjustments} 算出的結果，改交易的資金來源（差額改算自有，不另外記現金異動），
	 * 每筆寫修改紀錄（欄位 allocation）。
	 */
	@Transactional
	public void reduceLoanAllocations(Long loanId, List<AllocationCut> cuts, String reason) {
		Long userId = currentUser.id();
		String clean = cleanReason(reason);
		LocalDateTime now = LocalDateTime.now(clock);
		for (AllocationCut cut : cuts) {
			Trade trade = findMineForEdit(cut.tradeId());
			String before = allocationText(userId, trade.getId());
			Map<Long, BigDecimal> kept = new LinkedHashMap<>();
			allocations.findByUserIdAndTradeId(userId, trade.getId()).forEach(a -> kept.put(a.getLoanId(), a.getAmount()));
			if (cut.to().signum() > 0) {
				kept.put(loanId, cut.to());
			}
			else {
				kept.remove(loanId);
			}
			allocations.deleteForTrade(userId, trade.getId());
			saveAllocations(trade, kept);
			String after = allocationText(userId, trade.getId());
			if (!Objects.equals(before, after)) {
				revisions.save(TradeRevision.of(trade.getId(), userId, now, TradeRevision.EDIT, "allocation", before,
						after, clean));
			}
		}
	}

	private BigDecimal lowestUndeployed(Long userId, Long loanId, Map<Long, BigDecimal> adjusted) {
		LoanUsage usage = portfolioReader.read(userId, loanId, adjusted).loans().get(loanId);
		return usage == null ? BigDecimal.ZERO : usage.lowestUndeployed();
	}


	/**
	 * 總資產走勢圖（DR-091）：每一天的股票市值（含質押中的股票）。用那天以前最新的收盤價；完全沒有收盤價的那檔用成本。
	 */
	@Transactional(readOnly = true)
	public Map<LocalDate, BigDecimal> stockValuesOn(List<LocalDate> days) {
		List<TradeEvent> events = trades.findByUserIdAndVoidedFalse(currentUser.id()).stream()
			.map(t -> new TradeEvent(t.getId(), t.getType(), t.getTradeDate(), t.getStockId(), t.getShares(),
					t.getAmount(), Map.of()))
			.toList();
		Set<Long> ids = events.stream().map(TradeEvent::stockId).collect(Collectors.toSet());
		Map<LocalDate, BigDecimal> out = new LinkedHashMap<>();
		for (LocalDate day : days) {
			Map<Long, BigDecimal> onDay = latestPrices(ids, day);
			out.put(day, NetWorthTrendCalculator.stockValueOn(events, day, (id, d) -> Optional.ofNullable(onDay.get(id))));
		}
		return out;
	}

	/** 最早一筆沒作廢交易的日期（走勢圖從哪個月開始）。 */
	@Transactional(readOnly = true)
	public Optional<LocalDate> firstTradeDate() {
		return trades.findByUserIdAndVoidedFalse(currentUser.id()).stream().map(Trade::getTradeDate)
			.min(Comparator.naturalOrder());
	}
	private Map<Long, BigDecimal> latestPrices(Collection<Long> stockIds, LocalDate asOf) {
		if (stockIds.isEmpty()) {
			return Map.of();
		}
		return prices.findLatestOnOrBefore(stockIds, asOf).stream()
			.collect(Collectors.toMap(StockPrice::getStockId, StockPrice::getClosePrice, (a, b) -> a));
	}

	/** 預估年配息：最近一次有金額的現金股利 × 年配息次數 × 股數；缺資料為 null。 */
	private static BigDecimal annualDividend(List<Dividend> notices, Integer times, long shares) {
		if (times == null) {
			return null;
		}
		return notices.stream()
			.filter(d -> d.getCashPerShare() != null)
			.findFirst()
			.map(d -> StockMetricsCalculator.annualDividend(d.getCashPerShare(), times, shares))
			.orElse(null);
	}

	/** 持股展開列最多列幾次最近除息。 */
	static final int RECENT_EX_DIVIDENDS = 4;

	/**
	 * 預估年配息的展開列（DR-093）：系統數的年配息次數、手動設定、下次配息（已公告、還沒發放）與最近除息。
	 * 下次配息的預估：已經除息用除息前一天的持股，還沒除息用今天的持股；扣二代健保（除息日當時的費率）。
	 */
	private DividendOutlook outlook(Stock stock, List<Dividend> notices, List<TradeEvent> events, LocalDate today,
			long sharesNow) {
		List<ExDividend> list = notices.stream()
			.map(d -> new ExDividend(d.getExDate(), d.getCashPerShare(), d.getPayDate()))
			.toList();
		DividendOutlook.NextDividend next = DividendScheduleCalculator.nextPayment(list, today)
			.map(x -> {
				long shares = x.exDate().isAfter(today) ? sharesNow
						: PortfolioCalculator.sharesOn(events, stock.getId(), x.exDate().minusDays(1));
				return shares <= 0 ? null
						: new DividendOutlook.NextDividend(x.payDate(), x.exDate(), x.cashPerShare(),
								netDividend(x.exDate(), x.cashPerShare(), stockRatioOn(notices, x.exDate()),
										stock.parValueForNhi(), shares));
			})
			.orElse(null);
		List<DividendOutlook.RecentDividend> recent = DividendScheduleCalculator.recent(list, today, RECENT_EX_DIVIDENDS)
			.stream()
			.map(x -> new DividendOutlook.RecentDividend(x.exDate(), x.cashPerShare()))
			.toList();
		return new DividendOutlook(DividendScheduleCalculator.timesPerYear(list, today), stock.getDividendsPerYear(),
				DividendScheduleCalculator.shortHistory(list, today), next, recent);
	}

	/** 「自有 40%、玉山質押 60%」：依各來源金額占持股成本的比例。 */
	private static String sourcesLabel(Position pos, Map<Long, String> loanNames) {
		BigDecimal total = pos.loanTags().values().stream().reduce(pos.ownTag(), BigDecimal::add);
		if (total.signum() <= 0) {
			return "—";
		}
		List<String> parts = new ArrayList<>();
		if (pos.ownTag().signum() > 0) {
			parts.add("自有 " + percent(pos.ownTag(), total) + "%");
		}
		pos.loanTags().forEach((loan, amount) -> parts.add(loanNames.getOrDefault(loan, "借款") + " "
				+ percent(amount, total) + "%"));
		return String.join("、", parts);
	}

	private static String percent(BigDecimal part, BigDecimal total) {
		return part.multiply(BigDecimal.valueOf(100)).divide(total, 0, RoundingMode.HALF_UP).toPlainString();
	}

	private List<SaleRow> recentSales(List<Trade> all, Portfolio portfolio, Map<Long, Stock> stockById) {
		Map<Long, RealizedSale> realized = portfolio.sales().stream()
			.collect(Collectors.toMap(RealizedSale::tradeId, s -> s, (a, b) -> a));
		return all.stream()
			.filter(t -> t.getType() == TradeType.SELL && !t.isVoided())
			.limit(RECENT_SALES)
			.map(t -> {
				Stock stock = stockById.get(t.getStockId());
				BigDecimal tradeAmount = FeeCalculator.tradeAmount(t.getShares(), t.getPrice());
				FeeCalculator.Rates r = feeRates(stock, t.getTradeDate());
				BigDecimal estimated = FeeCalculator.sellProceeds(tradeAmount,
						FeeCalculator.fee(tradeAmount, t.getShares(), r), FeeCalculator.tax(tradeAmount, r));
				RealizedSale sale = realized.get(t.getId());
				return new SaleRow(t.getId(), t.getTradeDate(), stock.getCode(), stock.getName(), t.getShares(),
						estimated, whole(t.getAmount()), whole(t.getAmount()).subtract(estimated),
						sale == null ? null : whole(sale.realized()));
			})
			.toList();
	}

	private List<TradeRow> tradeRows(Long userId, List<Trade> all, Map<Long, Stock> stockById) {
		Set<Long> revised = new HashSet<>(revisions.findRevisedTradeIds(userId));
		Set<Long> auto = autoSplitRecords.findTradeIdsByUserId(userId);
		Map<Long, String> accountNames = accounts.findByUserIdOrderByIdAsc(userId).stream()
			.collect(Collectors.toMap(CashAccount::getId, CashAccount::getName));
		return all.stream().map(t -> {
			Stock stock = stockById.get(t.getStockId());
			SystemFees system = t.actualEditable() ? systemFees(t, stock) : null;
			return new TradeRow(t.getId(), t.getTradeDate(), t.getType().label(), stock.getCode(), stock.getName(),
					t.getShares(), t.getPrice(), wholeOrNull(t.getFee()), wholeOrNull(t.getTax()), whole(t.getAmount()),
					t.getAccountId() == null ? "—" : accountNames.getOrDefault(t.getAccountId(), "—"),
					revised.contains(t.getId()) && !t.isVoided(), t.isVoided(), auto.contains(t.getId()),
					system == null ? null : actualCell(t, system), system == null ? null : system.fee(),
					system == null ? null : system.tax(), t.getType().isCorporateAction());
		}).toList();
	}

	// ---------- 用實際金額取代系統算的：交易的手續費、證交稅（DR-092 第 2 階段） ----------

	/** 系統照交易日的費率算的手續費、證交稅（買進沒有證交稅，為 null）。 */
	private record SystemFees(BigDecimal fee, BigDecimal tax) {

		BigDecimal total() {
			return tax == null ? fee : fee.add(tax);
		}

	}

	private SystemFees systemFees(Trade t, Stock stock) {
		BigDecimal tradeAmount = FeeCalculator.tradeAmount(t.getShares(), t.getPrice());
		FeeCalculator.Rates r = feeRates(stock, t.getTradeDate());
		return new SystemFees(FeeCalculator.fee(tradeAmount, t.getShares(), r),
				t.getType() == TradeType.SELL ? FeeCalculator.tax(tradeAmount, r) : null);
	}

	/** 手續費＋證交稅的狀態：對過的「實際 · 依據」；沒對過、和系統算的一樣是「系統算」；其他是「還沒對過」。 */
	private static ActualCell actualCell(Trade t, SystemFees system) {
		BigDecimal recorded = t.getTax() == null ? t.getFee() : t.getFee().add(t.getTax());
		BigDecimal difference = recorded.subtract(system.total());
		boolean same = difference.signum() == 0;
		boolean confirmed = t.getActualBasis() != null;
		String label = confirmed ? "實際 · " + t.getActualBasis().label() : same ? "系統算" : "還沒對過";
		return new ActualCell(system.total(), same ? null : difference, confirmed, label);
	}

	/**
	 * 照對帳單把手續費、證交稅（賣出還有實際入帳）改成實際金額：走一般修改的同一段（寫修改紀錄，原因＝依據；
	 * 自動記的現金異動跟著改；資金來源不能超過總成本），再標「實際 · 依據」。別人的 → NotFoundException。
	 * sellAmount：賣出的實際入帳，空白＝成交金額 − 手續費 − 證交稅；買進不用。
	 */
	@Transactional
	public Trade confirmTradeActual(Long id, BigDecimal fee, BigDecimal tax, BigDecimal sellAmount, ActualBasis basis,
			String otherReason) {
		Trade trade = findMineActive(id);
		if (!trade.actualEditable()) {
			throw new TradeValidationException("只有買進、賣出可以改手續費、證交稅");
		}
		if (basis == null) {
			throw new TradeValidationException("請選依據");
		}
		if (fee == null || (trade.getType() == TradeType.SELL && tax == null)) {
			throw new TradeValidationException(trade.getType() == TradeType.SELL ? "請填手續費和證交稅" : "請填手續費");
		}
		String reason = basis.label();
		if (basis == ActualBasis.OTHER) {
			String text = cleanReason(otherReason);
			if (text == null) {
				throw new TradeValidationException("選「其他」要寫原因");
			}
			reason = basis.label() + "：" + text;
		}
		Trade edited = edit(id, withFees(trade, fee, tax, sellAmount), reason);
		changeBasis(edited, basis, reason);
		return edited;
	}

	/** 依據也寫修改紀錄（欄位 actualBasis）；金額改了的那次 edit 已經照 snapshot 寫過清掉依據的紀錄。 */
	private void changeBasis(Trade trade, ActualBasis basis, String reason) {
		ActualBasis old = trade.getActualBasis();
		if (old == basis) {
			return;
		}
		if (basis == null) {
			trade.clearActual();
		}
		else {
			trade.markActual(basis);
		}
		trades.flush();
		revisions.save(TradeRevision.of(trade.getId(), trade.getUserId(), LocalDateTime.now(clock), TradeRevision.EDIT,
				"actualBasis", old == null ? null : old.name(), basis == null ? null : basis.name(), reason));
	}

	/** 改回系統算的：手續費、證交稅、賣出入帳照當天費率重算，不再標「實際」。 */
	@Transactional
	public Trade revertTradeActual(Long id) {
		Trade trade = findMineActive(id);
		if (!trade.actualEditable()) {
			throw new TradeValidationException("只有買進、賣出可以改手續費、證交稅");
		}
		Trade edited = edit(id, withFees(trade, null, null, null), REVERT_REASON);
		changeBasis(edited, null, REVERT_REASON);
		return edited;
	}

	private static final String REVERT_REASON = "改回系統算的";

	/** 原本的交易內容，只換手續費、證交稅、賣出入帳（null＝照系統算的重算）。 */
	private TradeForm withFees(Trade trade, BigDecimal fee, BigDecimal tax, BigDecimal sellAmount) {
		TradeForm f = form(trade.getId());
		return new TradeForm(f.type(), f.date(), f.stockCode(), f.accountId(), f.shares(), f.price(), fee,
				trade.getType() == TradeType.SELL ? tax : null, trade.getType() == TradeType.SELL ? sellAmount : null,
				f.allocations());
	}

	/**
	 * 已經除息（最近 N 天，個人設定，預設 180）、除息前一天有持股、而且除息日以後還沒記這檔股票的配息 → 建議入帳金額與二代健保。
	 */
	private List<DividendSuggestion> suggestions(Long userId, Portfolio portfolio, LocalDate today) {
		List<TradeEvent> events = trades.findByUserIdAndVoidedFalse(userId).stream()
			.map(t -> new TradeEvent(t.getId(), t.getType(), t.getTradeDate(), t.getStockId(), t.getShares(),
					t.getAmount(), Map.of()))
			.toList();
		Set<Long> stockIds = events.stream().map(TradeEvent::stockId).collect(Collectors.toSet());
		if (stockIds.isEmpty()) {
			return List.of();
		}
		List<CashMovement> received = movements.findByUserIdAndTypeAndVoidedFalse(userId, CashMovementType.DIVIDEND);
		Map<Long, Stock> stockById = stocks.findByIdIn(new ArrayList<>(stockIds)).stream()
			.collect(Collectors.toMap(Stock::getId, s -> s));
		int suggestDays = rates.reminderDays(RateKind.DIVIDEND_REMINDER_DAYS, DEFAULT_SUGGEST_DAYS);
		List<DividendSuggestion> result = new ArrayList<>();
		for (Dividend d : dividends.findByStockIdInOrderByExDateDesc(stockIds)) {
			if (d.getCashPerShare() == null || d.getCashPerShare().signum() <= 0 || d.getExDate().isAfter(today)
					|| d.getExDate().isBefore(today.minusDays(suggestDays))) {
				continue;
			}
			long shares = PortfolioCalculator.sharesOn(events, d.getStockId(), d.getExDate().minusDays(1));
			if (shares <= 0 || dividendRecorded(received, d)) {
				continue;
			}
			BigDecimal gross = StockMetricsCalculator.cashDividend(shares, d.getCashPerShare());
			Stock stock = stockById.get(d.getStockId());
			// 二代健保依除息日當時的費率與門檻；同一次有配股的，配股照實際面額一起算（DR-097）
			BigDecimal nhi = nhiOf(d.getExDate(), gross, d.getStockRatio(), stock.parValueForNhi(), shares);
			result.add(new DividendSuggestion(stock.getCode(), stock.getName(), d.getExDate(), shares,
					trim(d.getCashPerShare()), gross, nhi, gross.subtract(nhi)));
		}
		return result;
	}

	/** 現金流的預估：和已公告的發放日（或除息日）差在這幾天內，就當作同一次配息，不重複列（現金流設計文件 6.1）。 */
	static final int SAME_DIVIDEND_DAYS = 45;

	/** 現金流的預估：看過去這幾天的配息歷史。 */
	static final int DIVIDEND_HISTORY_DAYS = 365;

	/**
	 * 現金流頁（現金流設計文件 6.1）：from 到 through 月底預計入帳的配息（扣二代健保）。
	 * <ul>
	 * <li>已公告：發放日在期間內。股數：還沒除息用今天的持股，已經除息用除息前一天的持股（除息後賣掉的照樣領）；
	 * 已經記了入帳的不列（和「已除息、還沒記入帳的配息」同一個判斷）。</li>
	 * <li>預估（今天有持股的才算）：過去一年的每一次配息往後推一年（發放日；沒有發放日用除息日那個月的 1 號，
	 * 但不早於 from）。每一筆有發放日的公告擋掉離它最近的一筆預估（相差在 {@link #sameDividendWindow} 天內）。
	 * 金額 ＝ 最近一次的每股現金股利 × 今天持股，二代健保照最近一次除息日的費率。</li>
	 * </ul>
	 */
	@Transactional(readOnly = true)
	public List<CashFlowCalculator.Line> dividendCashFlowLines(LocalDate from, YearMonth through) {
		Long userId = currentUser.id();
		LocalDate today = today();
		LocalDate end = through.atEndOfMonth();
		Map<Long, Long> held = portfolioOf(userId).positions().values().stream()
			.filter(p -> p.shares() > 0)
			.collect(Collectors.toMap(Position::stockId, Position::shares));
		List<TradeEvent> events = activeTradeEvents(userId);
		// 今天有持股的，加上以前有過交易的（除息後才賣掉的，已公告的配息照樣領）
		Set<Long> stockIds = new HashSet<>(held.keySet());
		events.forEach(t -> stockIds.add(t.stockId()));
		if (stockIds.isEmpty()) {
			return List.of();
		}
		List<CashMovement> received = movements.findByUserIdAndTypeAndVoidedFalse(userId, CashMovementType.DIVIDEND);
		Map<Long, Stock> stockById = stocks.findByIdIn(new ArrayList<>(stockIds)).stream()
			.collect(Collectors.toMap(Stock::getId, s -> s));
		Map<Long, List<Dividend>> allByStock = dividends.findByStockIdInOrderByExDateDesc(stockIds).stream()
			.collect(Collectors.groupingBy(Dividend::getStockId, LinkedHashMap::new, Collectors.toList()));
		List<CashFlowCalculator.Line> lines = new ArrayList<>();
		for (Map.Entry<Long, List<Dividend>> e : allByStock.entrySet()) {
			Stock stock = stockById.get(e.getKey());
			long sharesNow = held.getOrDefault(e.getKey(), 0L);
			List<Dividend> all = e.getValue();
			// 有現金股利的（新的在前）；配股比例另外從全部的除權息找
			List<Dividend> notices = all.stream()
				.filter(d -> d.getCashPerShare() != null && d.getCashPerShare().signum() > 0)
				.toList();
			if (notices.isEmpty()) {
				continue;
			}
			// 已公告
			for (Dividend d : notices) {
				LocalDate pay = d.getPayDate();
				if (pay == null || pay.isBefore(from) || pay.isAfter(end)) {
					continue;
				}
				long shares = d.getExDate().isAfter(today) ? sharesNow
						: PortfolioCalculator.sharesOn(events, d.getStockId(), d.getExDate().minusDays(1));
				if (shares <= 0 || dividendRecorded(received, d)) {
					continue;
				}
				lines.add(dividendLine(stock, pay, shares, d.getExDate(), d.getCashPerShare(), all, false));
			}
			if (sharesNow > 0) {
				lines.addAll(estimatedDividends(stock, notices, all, sharesNow, from, through, today));
			}
		}
		return lines;
	}

	/** 一筆預估：去年那次配息 source，推到今年的 date。 */
	private record Projected(Dividend source, LocalDate date) {
	}

	/** 預估：最近一次（除息日最晚的）每股現金股利 × 今天持股；已經公告的那幾次不列。 */
	private List<CashFlowCalculator.Line> estimatedDividends(Stock stock, List<Dividend> notices, List<Dividend> all,
			long sharesNow, LocalDate from, YearMonth through, LocalDate today) {
		LocalDate historyFrom = today.minusDays(DIVIDEND_HISTORY_DAYS);
		List<Projected> candidates = new ArrayList<>();
		for (Dividend d : notices) {
			LocalDate past = d.getPayDate() != null ? d.getPayDate() : d.getExDate();
			if (past.isAfter(today) || past.isBefore(historyFrom)) {
				continue;
			}
			LocalDate projected = d.getPayDate() != null ? d.getPayDate().plusYears(1)
					: YearMonth.from(d.getExDate().plusYears(1)).atDay(1);
			YearMonth month = YearMonth.from(projected);
			if (month.isBefore(YearMonth.from(from)) || month.isAfter(through)
					|| (d.getPayDate() != null && projected.isBefore(from))) {
				continue;
			}
			candidates.add(new Projected(d, projected.isBefore(from) ? from : projected));
		}
		// 每一筆有發放日的公告，擋掉離它最近、還沒被擋的一筆預估
		int window = sameDividendWindow(stock, all, today);
		Set<Projected> suppressed = new HashSet<>();
		for (Dividend n : notices) {
			if (n.getPayDate() == null) {
				continue;
			}
			candidates.stream()
				.filter(c -> c.source() != n && !suppressed.contains(c))
				.map(c -> Map.entry(c, distance(n, c, window)))
				.filter(x -> x.getValue() >= 0)
				.min(Comparator.comparingLong(Map.Entry::getValue))
				.ifPresent(x -> suppressed.add(x.getKey()));
		}
		Dividend latest = notices.get(0);
		return candidates.stream()
			.filter(c -> !suppressed.contains(c))
			.map(c -> dividendLine(stock, c.date(), sharesNow, latest.getExDate(), latest.getCashPerShare(), all, true))
			.toList();
	}

	/**
	 * 「同一次配息」的天數：min(45, 365 ÷ (2 × 年配息次數))，月配息約 15 天，下個月的預估才不會被這個月的公告擋掉。
	 * 年配息次數用股票頁手動設定的，沒設定用過去一年實際除息的次數；都沒有用 45。
	 */
	private static int sameDividendWindow(Stock stock, List<Dividend> all, LocalDate today) {
		Integer times = stock.getDividendsPerYear();
		if (times == null) {
			times = DividendScheduleCalculator.timesPerYear(all.stream()
				.map(d -> new ExDividend(d.getExDate(), d.getCashPerShare(), d.getPayDate()))
				.toList(), today);
		}
		if (times == null || times <= 0) {
			return SAME_DIVIDEND_DAYS;
		}
		return Math.min(SAME_DIVIDEND_DAYS, DIVIDEND_HISTORY_DAYS / (2 * times));
	}

	/**
	 * 公告 n 和預估 c 相差幾天：發放日和推算的日子、或除息日和去年除息日一年後，取在 window 天內的較小者；
	 * 都超過 window 回傳 −1（不是同一次配息）。
	 */
	private static long distance(Dividend n, Projected c, int window) {
		LocalDate projectedPay = c.source().getPayDate() != null ? c.source().getPayDate().plusYears(1) : null;
		long best = -1;
		if (projectedPay != null) {
			long pay = Math.abs(ChronoUnit.DAYS.between(n.getPayDate(), projectedPay));
			if (pay <= window) {
				best = pay;
			}
		}
		long ex = Math.abs(ChronoUnit.DAYS.between(n.getExDate(), c.source().getExDate().plusYears(1)));
		if (ex <= window && (best < 0 || ex < best)) {
			best = ex;
		}
		return best;
	}

	/** 這次除息已經記了入帳：這檔股票有入帳日在除息日以後（含）的配息（配息建議、現金流共用）。 */
	private static boolean dividendRecorded(List<CashMovement> received, Dividend d) {
		return received.stream()
			.anyMatch(m -> d.getStockId().equals(m.getStockId()) && !m.getMovementDate().isBefore(d.getExDate()));
	}

	/** 一筆配息：應領 − 二代健保（除息日當時的費率，同一次配股照實際面額，DR-097）。 */
	private CashFlowCalculator.Line dividendLine(Stock stock, LocalDate date, long shares, LocalDate exDate,
			BigDecimal cashPerShare, List<Dividend> notices, boolean estimate) {
		BigDecimal amount = netDividend(exDate, cashPerShare, stockRatioOn(notices, exDate), stock.parValueForNhi(),
				shares);
		return new CashFlowCalculator.Line(date, CashFlowCalculator.Category.DIVIDEND, amount, null, estimate,
				stock.getCode() + " 配息 · " + money.plain(BigDecimal.valueOf(shares)) + " 股 × "
						+ trim(cashPerShare).toPlainString());
	}


	// ---------- 用實際金額取代系統算的：配息（DR-092 第 1 階段） ----------

	/** 股票頁「最近的配息」最多幾筆。 */
	static final int RECENT_DIVIDENDS = 10;

	/**
	 * 最近的配息（新的在前）：記的金額和系統算的並列。系統算的＝入帳日以前（含）最近一次除息的應領 − 二代健保，
	 * 股數用除息前一天的持股，費率用除息日當時的（和「已除息、還沒記入帳的配息」同一套算法）。
	 */
	@Transactional(readOnly = true)
	public List<DividendRecordRow> dividendRecords() {
		Long userId = currentUser.id();
		List<CashMovement> received = movements.findByUserIdAndTypeAndVoidedFalse(userId, CashMovementType.DIVIDEND)
			.stream()
			.sorted(Comparator.comparing(CashMovement::getMovementDate).thenComparing(CashMovement::getId).reversed())
			.limit(RECENT_DIVIDENDS)
			.toList();
		if (received.isEmpty()) {
			return List.of();
		}
		List<TradeEvent> events = activeTradeEvents(userId);
		Set<Long> stockIds = received.stream().map(CashMovement::getStockId).collect(Collectors.toSet());
		Map<Long, Stock> stockById = stocks.findByIdIn(new ArrayList<>(stockIds)).stream()
			.collect(Collectors.toMap(Stock::getId, s -> s));
		List<Dividend> notices = dividends.findByStockIdInOrderByExDateDesc(stockIds);
		List<DividendRecordRow> rows = new ArrayList<>();
		for (CashMovement m : received) {
			BigDecimal system = systemDividend(m, events, notices).orElse(null);
			Stock stock = stockById.get(m.getStockId());
			boolean confirmed = m.getActualBasis() != null;
			// 和全部異動頁同一套（ActualAmountService.cell）：沒對過、和系統算的不一樣（以前用一般修改改過）是「還沒對過」
			boolean same = system != null && m.getAmount().compareTo(system) == 0;
			String status = confirmed ? "實際 · " + m.getActualBasis().label() : same ? "系統算" : "還沒對過";
			rows.add(new DividendRecordRow(m.getId(), m.getMovementDate(), stock.getCode() + " " + stock.getName(),
					m.getAmount(), system, system == null ? null : m.getAmount().subtract(system), confirmed, status));
		}
		return rows;
	}

	/**
	 * 好幾筆配息的系統算金額（全部異動頁用，DR-092 第 2 階段）：key＝現金異動 id，找不到除息資料的不在結果裡。
	 * 算法和 {@link #dividendRecords} 一樣；傳進來的必須是登入者的紀錄。
	 */
	@Transactional(readOnly = true)
	public Map<Long, BigDecimal> systemDividends(Collection<CashMovement> received) {
		List<CashMovement> list = received.stream()
			.filter(m -> m.getType() == CashMovementType.DIVIDEND && m.getStockId() != null)
			.toList();
		if (list.isEmpty()) {
			return Map.of();
		}
		List<TradeEvent> events = activeTradeEvents(currentUser.id());
		Set<Long> stockIds = list.stream().map(CashMovement::getStockId).collect(Collectors.toSet());
		List<Dividend> notices = dividends.findByStockIdInOrderByExDateDesc(stockIds);
		Map<Long, BigDecimal> result = new HashMap<>();
		for (CashMovement m : list) {
			systemDividend(m, events, notices).ifPresent(v -> result.put(m.getId(), v));
		}
		return result;
	}

	/** 把一筆配息改成實際金額（DR-092）：別人的 → NotFoundException。 */
	@Transactional
	public CashMovement confirmDividend(Long movementId, BigDecimal amount, ActualBasis basis, String otherReason) {
		return cashMovements.confirmActual(movementId, amount, basis, otherReason);
	}

	/** 改回系統算的（DR-092）；找不到除息資料時沒有系統算的金額，不能改回。 */
	@Transactional
	public CashMovement revertDividend(Long movementId) {
		Long userId = currentUser.id();
		CashMovement m = movements.findByIdAndUserId(movementId, userId)
			.orElseThrow(() -> new NotFoundException("找不到這筆異動"));
		BigDecimal system = systemDividend(m, activeTradeEvents(userId),
				m.getStockId() == null ? List.of() : dividends.findByStockIdInOrderByExDateDesc(Set.of(m.getStockId())))
			.orElseThrow(() -> new TradeValidationException("找不到這筆配息的除息資料，沒有系統算的金額可以改回"));
		return cashMovements.revertActual(movementId, system);
	}

	/** 系統算的入帳金額：入帳日以前（含）最近一次有現金股利的除息；除息前一天沒有持股或找不到除息時為空。 */
	private Optional<BigDecimal> systemDividend(CashMovement m, List<TradeEvent> events, List<Dividend> notices) {
		return notices.stream()
			.filter(d -> d.getStockId().equals(m.getStockId()) && d.getCashPerShare() != null
					&& d.getCashPerShare().signum() > 0 && !d.getExDate().isAfter(m.getMovementDate()))
			.max(Comparator.comparing(Dividend::getExDate))
			.flatMap(d -> {
				long shares = PortfolioCalculator.sharesOn(events, d.getStockId(), d.getExDate().minusDays(1));
				return shares <= 0 ? Optional.empty() : Optional.of(netDividend(d, shares));
			});
	}

	/** 應領 − 二代健保（除息日當時的費率與門檻）。 */
	private BigDecimal netDividend(Dividend d, long shares) {
		BigDecimal par = stocks.findById(d.getStockId()).map(Stock::parValueForNhi).orElse(Stock.DEFAULT_PAR_VALUE);
		return netDividend(d.getExDate(), d.getCashPerShare(), d.getStockRatio(), par, shares);
	}

	private BigDecimal netDividend(LocalDate exDate, BigDecimal cashPerShare, BigDecimal stockRatio, BigDecimal parValue,
			long shares) {
		BigDecimal gross = StockMetricsCalculator.cashDividend(shares, cashPerShare);
		return gross.subtract(nhiOf(exDate, gross, stockRatio, parValue, shares));
	}

	/**
	 * 一次股利的二代健保：現金 ＋ 同一次配股的股數 × 實際面額（DR-097），除息日當時的費率與門檻。
	 * 從現金股利扣；只配股、沒有現金的那次不會有入帳，這裡不處理。
	 */
	private BigDecimal nhiOf(LocalDate exDate, BigDecimal gross, BigDecimal stockRatio, BigDecimal parValue, long shares) {
		BigDecimal rate = rates.findEffective(RateKind.NHI_SUPPLEMENT_RATE, exDate).orElse(BigDecimal.ZERO);
		BigDecimal threshold = rates.findEffective(RateKind.NHI_SUPPLEMENT_THRESHOLD, exDate).orElse(MAX_AMOUNT);
		return StockMetricsCalculator.nhi(gross, StockMetricsCalculator.stockDividendShares(shares, stockRatio), parValue,
				rate, threshold);
	}

	/** 同一天除權的每股配股（沒有就 null）。 */
	private static BigDecimal stockRatioOn(List<Dividend> notices, LocalDate exDate) {
		return notices.stream()
			.filter(d -> d.getExDate().equals(exDate) && d.getStockRatio() != null)
			.map(Dividend::getStockRatio)
			.findFirst()
			.orElse(null);
	}

	private List<TradeEvent> activeTradeEvents(Long userId) {
		return trades.findByUserIdAndVoidedFalse(userId).stream()
			.map(t -> new TradeEvent(t.getId(), t.getType(), t.getTradeDate(), t.getStockId(), t.getShares(),
					t.getAmount(), Map.of()))
			.toList();
	}
	// ---------- 檢查 ----------

	private Map<Long, BigDecimal> allocationsOf(TradeType type, List<AllocationLine> lines) {
		Map<Long, BigDecimal> result = new LinkedHashMap<>();
		for (AllocationLine line : lines) {
			if (line == null || line.loanId() == null || line.amount() == null || line.amount().signum() == 0) {
				continue;
			}
			if (type != TradeType.OPENING && type != TradeType.BUY) {
				throw new TradeValidationException("只有期初持股與買進要選資金來源");
			}
			checkWhole(line.amount(), "資金來源金額", true);
			Loan loan = loans.findByIdAndUserId(line.loanId(), currentUser.id())
				.orElseThrow(() -> new NotFoundException("找不到這筆借款"));
			if (loan.isVoided()) {
				throw new TradeValidationException("「" + loan.getName() + "」已經作廢");
			}
			result.merge(loan.getId(), line.amount(), BigDecimal::add);
		}
		return result;
	}

	private void saveAllocations(Trade trade, Map<Long, BigDecimal> loanAllocations) {
		loanAllocations.forEach((loanId, amount) -> allocations.save(SourceAllocation.of(trade.getId(),
				trade.getUserId(), loanId, amount)));
	}

	private Stock findStock(String code) {
		if (code == null || code.isEmpty()) {
			throw new TradeValidationException("請輸入股票代號");
		}
		return stocks.findByCode(code)
			.orElseThrow(() -> new TradeValidationException("找不到這個上市或上櫃股票代號：" + code));
	}

	private CashAccount findMyAccount(Long accountId) {
		if (accountId == null) {
			throw new TradeValidationException("請選擇帳戶");
		}
		return accounts.findByIdAndUserId(accountId, currentUser.id())
			.orElseThrow(() -> new NotFoundException("找不到這個帳戶"));
	}

	private Trade findMineForEdit(Long id) {
		Trade t = trades.findForUpdate(id, currentUser.id()).orElseThrow(() -> new NotFoundException("找不到這筆交易"));
		if (t.isVoided()) {
			throw new TradeValidationException("這筆交易已經作廢");
		}
		return t;
	}

	private void checkDate(LocalDate date) {
		if (date == null) {
			throw new TradeValidationException("請選擇日期");
		}
		if (date.isAfter(today())) {
			throw new TradeValidationException("日期不能晚於今天");
		}
		if (date.isBefore(MIN_DATE)) {
			throw new TradeValidationException("日期要在 2000-01-01 之後");
		}
	}

	private void checkNotBeforeOpening(Long accountId, LocalDate date) {
		Optional<LocalDate> opening = movements
			.findByUserIdAndAccountIdAndTypeAndVoidedFalse(currentUser.id(), accountId, CashMovementType.OPENING)
			.map(CashMovement::getMovementDate);
		if (opening.isPresent() && date.isBefore(opening.get())) {
			throw new TradeValidationException("日期不能早於這個帳戶的初始現金餘額日期（" + opening.get() + "）");
		}
	}

	private static BigDecimal checkPrice(BigDecimal price, String missing) {
		if (price == null) {
			throw new TradeValidationException(missing);
		}
		if (price.signum() <= 0 || price.compareTo(MAX_PRICE) >= 0) {
			throw new TradeValidationException("價格要大於 0");
		}
		if (price.stripTrailingZeros().scale() > 4) {
			throw new TradeValidationException("價格小數最多 4 位");
		}
		return price;
	}

	private static BigDecimal checkWhole(BigDecimal amount, String label, boolean positive) {
		if (amount == null) {
			throw new TradeValidationException("請輸入" + label);
		}
		if (amount.abs().compareTo(MAX_AMOUNT) >= 0) {
			throw new TradeValidationException(label + "太大");
		}
		if (amount.stripTrailingZeros().scale() > 0) {
			throw new TradeValidationException(label + "只能是整數元");
		}
		if (positive ? amount.signum() <= 0 : amount.signum() < 0) {
			throw new TradeValidationException(label + (positive ? "要大於 0" : "不能是負數"));
		}
		return amount;
	}

	private static String cleanReason(String reason) {
		if (reason == null || reason.isBlank()) {
			return null;
		}
		String stripped = reason.strip();
		if (stripped.length() > 200) {
			throw new TradeValidationException("原因最多 200 個字");
		}
		return stripped;
	}

	private static CashMovementType cashType(TradeType type) {
		return switch (type) {
			case BUY -> CashMovementType.STOCK_BUY;
			case CAPITAL_REDUCTION -> CashMovementType.STOCK_REDUCTION;
			default -> CashMovementType.STOCK_SELL;
		};
	}

	private Map<String, String> snapshot(Trade t, String allocationText) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("tradeDate", String.valueOf(t.getTradeDate()));
		values.put("accountId", t.getAccountId() == null ? null : t.getAccountId().toString());
		values.put("shares", Long.toString(t.getShares()));
		values.put("price", plain(t.getPrice()));
		values.put("fee", plain(t.getFee()));
		values.put("tax", plain(t.getTax()));
		values.put("amount", plain(t.getAmount()));
		values.put("allocation", allocationText);
		values.put("actualBasis", t.getActualBasis() == null ? null : t.getActualBasis().name());
		return values;
	}

	private String allocationText(Long userId, Long tradeId) {
		String text = allocations.findByUserIdAndTradeId(userId, tradeId).stream()
			.sorted(Comparator.comparing(SourceAllocation::getLoanId))
			.map(a -> a.getLoanId() + ":" + plain(a.getAmount()))
			.collect(Collectors.joining(","));
		return text.isEmpty() ? null : text;
	}

	private static boolean sameAmount(BigDecimal a, BigDecimal b) {
		return a == null ? b == null : b != null && a.compareTo(b) == 0;
	}

	/** 股數或價格改了、而這個欄位還是舊值時回傳 null（重算）；否則用使用者送來的值。 */
	private static BigDecimal staleOrSubmitted(boolean repriced, BigDecimal submitted, BigDecimal stored) {
		return repriced && sameAmount(submitted, stored) ? null : submitted;
	}

	private static String plain(BigDecimal value) {
		return value == null ? null : value.stripTrailingZeros().toPlainString();
	}

	/** 去掉多餘的小數 0，但不變成 6E+1 這種科學記號。 */
	private static BigDecimal trim(BigDecimal value) {
		BigDecimal stripped = value.stripTrailingZeros();
		return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
	}

	private static BigDecimal whole(BigDecimal value) {
		return value.setScale(0, RoundingMode.HALF_UP);
	}

	private static BigDecimal wholeOrNull(BigDecimal value) {
		return value == null ? null : whole(value);
	}

}
