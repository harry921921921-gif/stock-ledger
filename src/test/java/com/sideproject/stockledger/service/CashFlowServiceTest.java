package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.calculator.CashFlowCalculator.Category;
import com.sideproject.stockledger.calculator.CashFlowCalculator.Line;
import com.sideproject.stockledger.calculator.CashFlowCalculator.Month;
import com.sideproject.stockledger.dto.CashAccountForm;
import com.sideproject.stockledger.dto.CashFlowView;
import com.sideproject.stockledger.dto.DividendForm;
import com.sideproject.stockledger.dto.LoanCard;
import com.sideproject.stockledger.dto.LoanForm;
import com.sideproject.stockledger.dto.RecurringItemForm;
import com.sideproject.stockledger.dto.TradeForm;
import com.sideproject.stockledger.entity.AmountMode;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.CashAccountType;
import com.sideproject.stockledger.entity.LoanOrigin;
import com.sideproject.stockledger.entity.LoanType;
import com.sideproject.stockledger.entity.RecurringCycle;
import com.sideproject.stockledger.entity.RecurringDirection;
import com.sideproject.stockledger.entity.RepaymentMethod;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;

/**
 * 現金流頁（現金流設計文件第 6、8 節）：配息、固定收支、借款三種還款方式各自吐出的預計進出，以及本月起 12 個月的合計。
 * 時鐘是真的今天，所以日期都用相對今天的月份（M ＝ 本月）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class CashFlowServiceTest {

	@Autowired
	private CashFlowService service;

	@Autowired
	private TradeService trades;

	@Autowired
	private LoanService loans;

	@Autowired
	private RecurringItemService recurring;

	@Autowired
	private CashAccountService accounts;

	@Autowired
	private AppUserRepository users;

	@Autowired
	private AppUserDetailsService userDetailsService;

	@Autowired
	private PasswordEncoder encoder;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private Clock clock;

	private LocalDate today;
	private YearMonth thisMonth;
	private Long bank;
	private Long settlement;
	private Long etf;

	@BeforeEach
	void setUp() {
		jdbc.update("DELETE FROM cash_movement_revision");
		jdbc.update("DELETE FROM cash_movement");
		jdbc.update("DELETE FROM source_allocation");
		jdbc.update("DELETE FROM trade_revision");
		jdbc.update("DELETE FROM trade");
		jdbc.update("DELETE FROM pledge_collateral");
		jdbc.update("DELETE FROM rate_setting WHERE loan_id IS NOT NULL");
		jdbc.update("DELETE FROM rate_setting WHERE user_id IS NOT NULL");
		jdbc.update("DELETE FROM loan");
		jdbc.update("DELETE FROM recurring_item");
		jdbc.update("DELETE FROM cash_account");
		jdbc.update("DELETE FROM stock_price");
		jdbc.update("DELETE FROM dividend");
		jdbc.update("DELETE FROM stock");
		createIfMissing("cf-amy");
		createIfMissing("cf-ben");
		loginAs("cf-amy");
		today = LocalDate.now(clock);
		thisMonth = YearMonth.from(today);
		bank = accounts.create(new CashAccountForm("土銀帳戶", CashAccountType.BANK_DEMAND, "土地銀行")).getId();
		settlement = accounts.create(new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券")).getId();
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('0056', '元大高股息', "
				+ "'ETF', 4, NOW())");
		etf = jdbc.queryForObject("SELECT id FROM stock WHERE code = '0056'", Long.class);
	}

	@AfterEach
	void logout() {
		SecurityContextHolder.clearContext();
	}

	// ---------- 配息（設計文件 6.1） ----------

	/**
	 * 0056 季配、16,000 股。去年 M+1、M+4、M+7、M+10 月有發放日（每股 1.07），今年 M+1 月已公告每股 1.5。
	 * M+1：已公告一筆 16,000 × 1.5 ＝ 24,000，二代健保 24,000 × 2.11% ＝ 506 → 23,494；去年同月的不再預估。
	 * M+4、M+7、M+10：各一筆預估，用最近一次的每股 1.5 × 今天持股，同樣扣 506。
	 */
	@Test
	void quarterlyAnnouncedAndEstimated() {
		holding(16000, today.minusYears(2));
		for (int k : new int[] { 1, 4, 7, 10 }) {
			LocalDate pay = thisMonth.plusMonths(k).minusYears(1).atDay(15);
			dividend(pay.minusDays(20), "1.07", pay);
		}
		dividend(thisMonth.plusMonths(1).atDay(1), "1.5", thisMonth.plusMonths(1).atDay(20));

		CashFlowView view = service.view();

		assertThat(view.currentMonth()).isEqualTo(thisMonth);
		assertThat(view.months()).hasSize(12);
		for (int i = 0; i < 12; i++) {
			List<Line> lines = lines(view.months().get(i), Category.DIVIDEND);
			if (i == 1) {
				assertThat(lines).singleElement().satisfies(l -> {
					assertThat(l.estimate()).isFalse();
					assertThat(l.date()).isEqualTo(thisMonth.plusMonths(1).atDay(20));
					assertThat(l.amount()).isEqualByComparingTo("23494");
					assertThat(l.interest()).isNull();
					assertThat(l.label()).isEqualTo("0056 配息 · 16,000 股 × 1.5");
				});
			}
			else if (i == 4 || i == 7 || i == 10) {
				LocalDate pay = thisMonth.plusMonths(i).atDay(15);
				assertThat(lines).singleElement().satisfies(l -> {
					assertThat(l.estimate()).isTrue();
					assertThat(l.date()).isEqualTo(pay);
					assertThat(l.amount()).isEqualByComparingTo("23494");
				});
			}
			else {
				assertThat(lines).as("第 %d 個月", i).isEmpty();
			}
		}
		assertThat(view.dividendTotal()).isEqualByComparingTo("93976");
	}

	/** 同一個月已經公告（發放日差 18 天，在前後 45 天內）：只列已公告的，不再預估。16,000 × 1.2 ＝ 19,200 沒達門檻不扣。 */
	@Test
	void announcedSuppressesEstimate() {
		holding(16000, today.minusYears(2));
		LocalDate lastYearPay = thisMonth.plusMonths(2).minusYears(1).atDay(10);
		dividend(lastYearPay.minusDays(20), "1", lastYearPay);
		dividend(thisMonth.plusMonths(2).atDay(1), "1.2", thisMonth.plusMonths(2).atDay(28));

		List<Line> lines = allLines(service.view(), Category.DIVIDEND);

		assertThat(lines).singleElement().satisfies(l -> {
			assertThat(l.estimate()).isFalse();
			assertThat(YearMonth.from(l.date())).isEqualTo(thisMonth.plusMonths(2));
			assertThat(l.amount()).isEqualByComparingTo("19200");
		});
	}

	/** 已經除息、還沒發放的：股數用除息前一天的持股；記了入帳以後（入帳日在除息日以後）就不再列。 */
	@Test
	void recordedDividendNotListed() {
		holding(16000, today.minusDays(60));
		dividend(today.minusDays(3), "1.07", today.plusDays(10));

		assertThat(allLines(service.view(), Category.DIVIDEND)).singleElement().satisfies(l -> {
			assertThat(l.estimate()).isFalse();
			assertThat(l.amount()).isEqualByComparingTo("17120");
		});

		trades.recordDividend(new DividendForm(today, settlement, "0056", new BigDecimal("17120"), BigDecimal.ZERO));

		assertThat(allLines(service.view(), Category.DIVIDEND)).isEmpty();
	}

	/** 沒有發放日的歷史：用除息日一年後的月份、那個月 1 號，標預估。 */
	@Test
	void historyWithoutPayDateUsesExDateMonth() {
		holding(16000, today.minusYears(2));
		dividend(thisMonth.plusMonths(3).minusYears(1).atDay(18), "1.07", null);

		assertThat(allLines(service.view(), Category.DIVIDEND)).singleElement().satisfies(l -> {
			assertThat(l.estimate()).isTrue();
			assertThat(l.date()).isEqualTo(thisMonth.plusMonths(3).atDay(1));
			assertThat(l.amount()).isEqualByComparingTo("17120");
		});
	}

	/** 沒有發放日、推算到本月的：日期是那個月 1 號，但不早於今天（本月只算今天以後）。 */
	@Test
	void historyWithoutPayDateNotBeforeToday() {
		holding(16000, today.minusYears(2));
		LocalDate ex = today.minusYears(1);
		if (ex.isBefore(today.minusDays(365))) {
			ex = ex.plusDays(1);
		}
		dividend(ex, "1.07", null);
		LocalDate monthStart = YearMonth.from(ex.plusYears(1)).atDay(1);
		LocalDate expected = monthStart.isBefore(today) ? today : monthStart;

		assertThat(allLines(service.view(), Category.DIVIDEND)).singleElement().satisfies(l -> {
			assertThat(l.estimate()).isTrue();
			assertThat(l.date()).isEqualTo(expected);
			assertThat(l.date()).isAfterOrEqualTo(today);
		});
	}

	/**
	 * 月配息 ETF（00929，年配 12 次 → 同一次配息的天數 min(45, 365 ÷ 24) ＝ 15）：下個月已公告，只擋掉下個月的預估，
	 * 再下個月的預估留著。12,000 股 × 0.2 ＝ 2,400，沒達二代健保門檻。
	 */
	@Test
	void monthlyEtfKeepsNextEstimate() {
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('00929', '復華台灣科技優息', "
				+ "'ETF', 12, NOW())");
		Long monthly = jdbc.queryForObject("SELECT id FROM stock WHERE code = '00929'", Long.class);
		trades.create(new TradeForm(TradeType.OPENING, today.minusYears(2), "00929", null, 12000L,
				new BigDecimal("18"), null, null, null, List.of()));
		for (int k = 1; k <= 3; k++) {
			LocalDate pay = thisMonth.plusMonths(k).minusYears(1).atDay(15);
			dividend(monthly, pay.minusDays(20), "0.2", pay);
		}
		dividend(monthly, thisMonth.plusMonths(1).atDay(1), "0.2", thisMonth.plusMonths(1).atDay(18));

		CashFlowView view = service.view();

		assertThat(lines(view.months().get(1), Category.DIVIDEND)).singleElement().satisfies(l -> {
			assertThat(l.estimate()).isFalse();
			assertThat(l.date()).isEqualTo(thisMonth.plusMonths(1).atDay(18));
			assertThat(l.amount()).isEqualByComparingTo("2400");
		});
		assertThat(lines(view.months().get(2), Category.DIVIDEND)).singleElement().satisfies(l -> {
			assertThat(l.estimate()).isTrue();
			assertThat(l.date()).isEqualTo(thisMonth.plusMonths(2).atDay(15));
			assertThat(l.amount()).isEqualByComparingTo("2400");
		});
		assertThat(lines(view.months().get(3), Category.DIVIDEND)).singleElement()
			.satisfies(l -> assertThat(l.estimate()).isTrue());
	}

	/**
	 * 月配息、去年下個月沒有配息（例如新加入的月份），這個月公告了下個月的：不能拿 45 天去擋掉再下個月的預估
	 * （月配息只看 15 天內）。
	 */
	@Test
	void monthlyEtfAnnouncementWithoutLastYearMatch() {
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('00929', '復華台灣科技優息', "
				+ "'ETF', 12, NOW())");
		Long monthly = jdbc.queryForObject("SELECT id FROM stock WHERE code = '00929'", Long.class);
		trades.create(new TradeForm(TradeType.OPENING, today.minusYears(2), "00929", null, 12000L,
				new BigDecimal("18"), null, null, null, List.of()));
		LocalDate lastYearPay = thisMonth.plusMonths(2).minusYears(1).atDay(15);
		dividend(monthly, lastYearPay.minusDays(20), "0.2", lastYearPay);
		dividend(monthly, thisMonth.plusMonths(1).atDay(1), "0.2", thisMonth.plusMonths(1).atDay(18));

		CashFlowView view = service.view();

		assertThat(lines(view.months().get(1), Category.DIVIDEND)).singleElement()
			.satisfies(l -> assertThat(l.estimate()).isFalse());
		assertThat(lines(view.months().get(2), Category.DIVIDEND)).singleElement()
			.satisfies(l -> assertThat(l.estimate()).isTrue());
	}

	/** 除息後才把股票全部賣掉：已公告的配息照樣領（股數用除息前一天的持股）；今天沒有持股，所以沒有預估。 */
	@Test
	void soldAfterExDateStillListed() {
		holding(16000, today.minusDays(60));
		dividend(today.minusDays(3), "1.07", today.plusDays(10));
		LocalDate lastYearPay = thisMonth.plusMonths(4).minusYears(1).atDay(15);
		dividend(lastYearPay.minusDays(20), "1.07", lastYearPay);
		trades.create(new TradeForm(TradeType.SELL, today.minusDays(1), "0056", settlement, 16000L,
				new BigDecimal("36"), null, null, null, List.of()));

		assertThat(allLines(service.view(), Category.DIVIDEND)).singleElement().satisfies(l -> {
			assertThat(l.estimate()).isFalse();
			assertThat(l.date()).isEqualTo(today.plusDays(10));
			assertThat(l.amount()).isEqualByComparingTo("17120");
			assertThat(l.label()).isEqualTo("0056 配息 · 16,000 股 × 1.07");
		});
	}

	// ---------- 固定收支（設計文件 6.2） ----------

	/**
	 * 「每月自己填」的不算；年繳 1,200 只落在繳費月份一次。繳費月份取 M+3（今天 2026-12 時就是 3 月），
	 * 才不會因為今天的日期讓那一期跑出 12 個月外。
	 */
	@Test
	void manualRecurringIgnored() {
		recurring.create(new RecurringItemForm("生活費", RecurringDirection.EXPENSE, AmountMode.MANUAL, null,
				RecurringCycle.MONTHLY, null, 10, bank, thisMonth, null));
		YearMonth due = thisMonth.plusMonths(3);
		recurring.create(new RecurringItemForm("網域年費", RecurringDirection.EXPENSE, AmountMode.FIXED,
				new BigDecimal("1200"), RecurringCycle.YEARLY, due.getMonthValue(), 15, bank, thisMonth, null));

		CashFlowView view = service.view();

		assertThat(allLines(view, Category.INCOME)).isEmpty();
		assertThat(allLines(view, Category.EXPENSE)).singleElement().satisfies(l -> {
			assertThat(l.date()).isEqualTo(due.atDay(15));
			assertThat(l.amount()).isEqualByComparingTo("-1200");
			assertThat(l.estimate()).isFalse();
			assertThat(l.label()).isEqualTo("網域年費");
		});
		assertThat(view.months().get(3).expense()).isEqualByComparingTo("-1200");
	}

	/** 固定收入是正數，每月一筆。 */
	@Test
	void fixedIncomeEveryMonth() {
		recurring.create(new RecurringItemForm("薪水", RecurringDirection.INCOME, AmountMode.FIXED,
				new BigDecimal("62000"), RecurringCycle.MONTHLY, null, 5, bank, thisMonth.plusMonths(1), null));

		CashFlowView view = service.view();

		assertThat(allLines(view, Category.INCOME)).hasSize(11)
			.allSatisfy(l -> assertThat(l.amount()).isEqualByComparingTo("62000"));
		assertThat(view.total().income()).isEqualByComparingTo("682000");
	}

	// ---------- 借款（設計文件 6.3） ----------

	/**
	 * 三種還款方式：
	 * <ul>
	 * <li>土銀信貸（每月固定還款，銀行每月扣 5,133，1 號扣款，下個月第一期）：M+1～M+11 每月一筆 −5,133，第一期利息
	 * 400,000 × 2.15% ÷ 12 ＝ 716.67 → 717。</li>
	 * <li>玉山質押（每月繳息、M+6 月 25 號到期還本，30 萬、3%）：每月 25 號一筆利息，到期那天再一筆 −300,000。</li>
	 * <li>質押0728（到期一次還本金＋利息，20 萬、4%，M+7 月 28 號到期）：到期那天一筆，金額 ＝ 資金來源頁的「到期要還」。</li>
	 * </ul>
	 */
	@Test
	void threeRepaymentMethods() {
		loans.create(new LoanForm("土銀信貸", LoanType.CREDIT, "土地銀行", LoanOrigin.EXISTING, new BigDecimal("400000"),
				today, new BigDecimal("400000"), new BigDecimal("2.15"), null, bank, 1, 84, thisMonth.plusMonths(1),
				null, RepaymentMethod.MONTHLY_FIXED, new BigDecimal("5133"), null, List.of(), null, null));
		LocalDate interestOnlyDue = thisMonth.plusMonths(6).atDay(25);
		loans.create(new LoanForm("玉山質押", LoanType.PLEDGE, "玉山銀行", LoanOrigin.EXISTING, new BigDecimal("300000"),
				today, new BigDecimal("300000"), new BigDecimal("3"), null, bank, 25, null, null, interestOnlyDue,
				RepaymentMethod.INTEREST_ONLY, null, null, List.of(), null, null));
		LocalDate bulletDue = thisMonth.plusMonths(7).atDay(28);
		loans.create(new LoanForm("質押0728", LoanType.PLEDGE, "玉山銀行", LoanOrigin.EXISTING, new BigDecimal("200000"),
				today.minusMonths(1), new BigDecimal("200000"), new BigDecimal("4"), null, bank, null, null, null,
				bulletDue, RepaymentMethod.BULLET, null, null, List.of(), null, null));

		CashFlowView view = service.view();
		List<Line> loanLines = allLines(view, Category.LOAN);

		// 每月固定還款
		List<Line> credit = loanLines.stream().filter(l -> l.label().startsWith("土銀信貸")).toList();
		assertThat(credit).hasSize(11);
		assertThat(credit).allSatisfy(l -> {
			assertThat(l.amount()).isEqualByComparingTo("-5133");
			assertThat(l.label()).isEqualTo("土銀信貸 每月扣款");
			assertThat(l.estimate()).isFalse();
		});
		assertThat(credit.get(0).date()).isEqualTo(thisMonth.plusMonths(1).atDay(1));
		assertThat(credit.get(0).interest()).isEqualByComparingTo("717");
		assertThat(lines(view.months().get(0), Category.LOAN).stream().filter(l -> l.label().startsWith("土銀信貸")))
			.isEmpty();

		// 每月繳息、到期還本：每期利息 ＝ 30 萬 × 3% × 天數 ÷ 365，無條件進位
		List<Line> interestOnly = loanLines.stream().filter(l -> l.label().startsWith("玉山質押")).toList();
		List<LocalDate> payDates = new ArrayList<>();
		for (YearMonth m = thisMonth; !m.isAfter(thisMonth.plusMonths(6)); m = m.plusMonths(1)) {
			if (m.atDay(25).isAfter(today)) {
				payDates.add(m.atDay(25));
			}
		}
		assertThat(interestOnly).hasSize(payDates.size() + 1);
		LocalDate previous = today;
		for (int i = 0; i < payDates.size(); i++) {
			Line l = interestOnly.get(i);
			BigDecimal expected = new BigDecimal("300000").multiply(new BigDecimal("0.03"))
				.multiply(BigDecimal.valueOf(ChronoUnit.DAYS.between(previous, payDates.get(i))))
				.divide(BigDecimal.valueOf(365), 0, RoundingMode.UP);
			assertThat(l.date()).isEqualTo(payDates.get(i));
			assertThat(l.amount()).isEqualByComparingTo(expected.negate());
			assertThat(l.interest()).isEqualByComparingTo(expected);
			previous = payDates.get(i);
		}
		assertThat(interestOnly.get(interestOnly.size() - 1)).satisfies(l -> {
			assertThat(l.date()).isEqualTo(interestOnlyDue);
			assertThat(l.amount()).isEqualByComparingTo("-300000");
			assertThat(l.interest()).isNull();
		});

		// 到期一次還本金＋利息：和資金來源頁的「到期要還」同一個數字
		BigDecimal amountAtDue = card("質押0728").amountAtDue();
		assertThat(loanLines.stream().filter(l -> l.label().startsWith("質押0728"))).singleElement().satisfies(l -> {
			assertThat(l.date()).isEqualTo(bulletDue);
			assertThat(l.amount()).isEqualByComparingTo(amountAtDue.negate());
			assertThat(l.interest()).isEqualByComparingTo(amountAtDue.subtract(new BigDecimal("200000")));
			assertThat(l.interest()).isPositive();
		});

		BigDecimal interestSum = loanLines.stream()
			.filter(l -> l.interest() != null)
			.map(Line::interest)
			.reduce(BigDecimal.ZERO, BigDecimal::add);
		assertThat(view.interestTotal()).isEqualByComparingTo(interestSum);
	}

	/**
	 * 每月繳息、到期日（M+3 月 10 號）不是繳息日（25 號）：M+2 月 25 號到到期日的最後一段利息，在到期那天另列一筆，
	 * 和本金同一天。利息 ＝ 30 萬 × 3% × 天數 ÷ 365，無條件進位。
	 */
	@Test
	void interestOnlyStubInterestOnDueDate() {
		LocalDate due = thisMonth.plusMonths(3).atDay(10);
		loans.create(new LoanForm("玉山質押", LoanType.PLEDGE, "玉山銀行", LoanOrigin.EXISTING, new BigDecimal("300000"),
				today, new BigDecimal("300000"), new BigDecimal("3"), null, bank, 25, null, null, due,
				RepaymentMethod.INTEREST_ONLY, null, null, List.of(), null, null));

		List<Line> onDue = allLines(service.view(), Category.LOAN).stream().filter(l -> l.date().equals(due)).toList();

		LocalDate lastPay = thisMonth.plusMonths(2).atDay(25);
		BigDecimal stub = interest300k(lastPay, due);
		assertThat(onDue).hasSize(2);
		assertThat(onDue).filteredOn(l -> l.interest() != null).singleElement().satisfies(l -> {
			assertThat(l.amount()).isEqualByComparingTo(stub.negate());
			assertThat(l.interest()).isEqualByComparingTo(stub);
			assertThat(l.label()).isEqualTo("玉山質押 到期前最後一段利息");
		});
		assertThat(onDue).filteredOn(l -> l.interest() == null).singleElement()
			.satisfies(l -> assertThat(l.amount()).isEqualByComparingTo("-300000"));
	}

	/**
	 * 每月繳息、已經過期還沒還：本金加上次繳息（自動記帳的最後一期）到今天的利息，一筆列在本月、日期今天；之後不再列每月利息。
	 */
	@Test
	void overdueInterestOnlyLandsInCurrentMonth() {
		LocalDate start = today.minusMonths(6);
		Long loanId = loans.create(new LoanForm("玉山質押", LoanType.PLEDGE, "玉山銀行", LoanOrigin.EXISTING,
				new BigDecimal("300000"), start, new BigDecimal("300000"), new BigDecimal("3"), null, bank, 25, null,
				null, today.minusDays(5), RepaymentMethod.INTEREST_ONLY, null, null, List.of(), null, null)).getId();
		LocalDate lastPaid = jdbc.queryForObject("SELECT MAX(movement_date) FROM cash_movement WHERE loan_id = ? "
				+ "AND type = 'LOAN_INTEREST' AND voided = FALSE", LocalDate.class, loanId);
		LocalDate interestFrom = lastPaid == null || !lastPaid.isAfter(start) ? start : lastPaid;
		BigDecimal interest = interest300k(interestFrom, today);

		CashFlowView view = service.view();

		assertThat(allLines(view, Category.LOAN)).singleElement().satisfies(l -> {
			assertThat(l.date()).isEqualTo(today);
			assertThat(l.amount()).isEqualByComparingTo(new BigDecimal("300000").add(interest).negate());
			assertThat(l.interest()).isEqualByComparingTo(interest);
			assertThat(l.label()).isEqualTo("玉山質押 到期還本（已經過期）");
		});
		assertThat(lines(view.months().get(0), Category.LOAN)).hasSize(1);
	}

	/** 已經過期還沒還的質押：列在本月（日期 ＝ 今天），金額 ＝ 資金來源頁的「到期要還」（利息算到今天）。 */
	@Test
	void overdueBulletLandsInCurrentMonth() {
		loans.create(new LoanForm("玉山質押", LoanType.PLEDGE, "玉山銀行", LoanOrigin.EXISTING, new BigDecimal("100000"),
				today.minusMonths(6), new BigDecimal("100000"), new BigDecimal("4"), null, bank, null, null, null,
				today.minusDays(5), RepaymentMethod.BULLET, null, null, List.of(), null, null));

		CashFlowView view = service.view();
		BigDecimal amountAtDue = card("玉山質押").amountAtDue();

		assertThat(lines(view.months().get(0), Category.LOAN)).singleElement().satisfies(l -> {
			assertThat(l.date()).isEqualTo(today);
			assertThat(l.amount()).isEqualByComparingTo(amountAtDue.negate());
			assertThat(l.label()).contains("（已經過期）");
		});
		assertThat(allLines(view, Category.LOAN)).hasSize(1);
		assertThat(service.tightestMonth()).hasValueSatisfying(m -> assertThat(m.month()).isEqualTo(thisMonth));
	}

	/** 到期在 12 個月以後的質押：不列本金，只列期間內的應計利息（金額 0），一年合計的利息才不會漏掉。 */
	@Test
	void bulletBeyondRangeOnlyInterest() {
		loans.create(new LoanForm("玉山質押", LoanType.PLEDGE, "玉山銀行", LoanOrigin.EXISTING, new BigDecimal("100000"),
				today, new BigDecimal("100000"), new BigDecimal("4"), null, bank, null, null, null,
				today.plusMonths(18), RepaymentMethod.BULLET, null, null, List.of(), null, null));

		CashFlowView view = service.view();
		LocalDate end = thisMonth.plusMonths(11).atEndOfMonth();
		BigDecimal expected = new BigDecimal("100000").multiply(new BigDecimal("0.04"))
			.multiply(BigDecimal.valueOf(ChronoUnit.DAYS.between(today, end.plusDays(1))))
			.divide(BigDecimal.valueOf(365), 0, RoundingMode.UP);

		assertThat(allLines(view, Category.LOAN)).singleElement().satisfies(l -> {
			assertThat(l.amount()).isZero();
			assertThat(l.interest()).isEqualByComparingTo(expected);
			assertThat(l.label()).contains("（期間內不到期，只算利息）");
		});
		assertThat(view.interestTotal()).isEqualByComparingTo(expected);
		assertThat(view.total().balance()).isZero();
	}

	// ---------- 多使用者 ----------

	@Test
	void otherUsersDataHidden() {
		holding(16000, today.minusDays(60));
		dividend(today.minusDays(3), "1.07", today.plusDays(10));
		recurring.create(new RecurringItemForm("薪水", RecurringDirection.INCOME, AmountMode.FIXED,
				new BigDecimal("62000"), RecurringCycle.MONTHLY, null, 5, bank, thisMonth, null));
		loans.create(new LoanForm("玉山質押", LoanType.PLEDGE, "玉山銀行", LoanOrigin.EXISTING, new BigDecimal("100000"),
				today, new BigDecimal("100000"), new BigDecimal("4"), null, bank, null, null, null,
				today.plusMonths(3), RepaymentMethod.BULLET, null, null, List.of(), null, null));
		assertThat(service.tightestMonth()).isPresent();

		loginAs("cf-ben");
		CashFlowView view = service.view();

		assertThat(view.months()).allSatisfy(m -> assertThat(m.lines()).isEmpty());
		assertThat(view.coveragePercent()).isNull();
		assertThat(service.tightestMonth()).isEmpty();
	}

	// ---------- 工具 ----------

	private void holding(long shares, LocalDate date) {
		trades.create(new TradeForm(TradeType.OPENING, date, "0056", null, shares, new BigDecimal("33"), null, null,
				null, List.of()));
	}

	private void dividend(LocalDate exDate, String cash, LocalDate payDate) {
		dividend(etf, exDate, cash, payDate);
	}

	private void dividend(Long stockId, LocalDate exDate, String cash, LocalDate payDate) {
		jdbc.update("INSERT INTO dividend (stock_id, ex_date, cash_per_share, pay_date, updated_at) "
				+ "VALUES (?, ?, ?, ?, NOW())", stockId, exDate, new BigDecimal(cash), payDate);
	}

	/** 30 萬、3% 從 from（含）到 to（不含）的利息，無條件進位到元。 */
	private static BigDecimal interest300k(LocalDate from, LocalDate to) {
		return new BigDecimal("300000").multiply(new BigDecimal("0.03"))
			.multiply(BigDecimal.valueOf(ChronoUnit.DAYS.between(from, to)))
			.divide(BigDecimal.valueOf(365), 0, RoundingMode.UP);
	}

	private LoanCard card(String name) {
		return loans.fundingView().loans().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
	}

	private static List<Line> lines(Month month, Category category) {
		return month.lines().stream().filter(l -> l.category() == category).toList();
	}

	private static List<Line> allLines(CashFlowView view, Category category) {
		return view.months().stream().flatMap(m -> lines(m, category).stream()).toList();
	}

	private void loginAs(String username) {
		UserDetails details = userDetailsService.loadUserByUsername(username);
		SecurityContextHolder.getContext().setAuthentication(
				UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
	}

	private void createIfMissing(String username) {
		if (!users.existsByUsername(username)) {
			users.save(AppUser.create(username, encoder.encode("password123"), username, Role.USER,
					LocalDateTime.now(clock)));
		}
	}

}
