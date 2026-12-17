package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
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
import com.sideproject.stockledger.calculator.InstallmentCalculator;
import com.sideproject.stockledger.dto.CashAccountForm;
import com.sideproject.stockledger.dto.CashMovementForm;
import com.sideproject.stockledger.dto.ConfirmRow;
import com.sideproject.stockledger.dto.DoneCheck;
import com.sideproject.stockledger.dto.LoanCard;
import com.sideproject.stockledger.dto.LoanFigures;
import com.sideproject.stockledger.dto.LoanPreview;
import com.sideproject.stockledger.dto.LoanForm;
import com.sideproject.stockledger.dto.NewPledgeLine;
import com.sideproject.stockledger.dto.OnboardingSummary;
import com.sideproject.stockledger.dto.OpeningForm;
import com.sideproject.stockledger.dto.SavedRow;
import com.sideproject.stockledger.dto.TradeForm;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.CashAccount;
import com.sideproject.stockledger.entity.CashAccountType;
import com.sideproject.stockledger.entity.CashMovementType;
import com.sideproject.stockledger.entity.LoanOrigin;
import com.sideproject.stockledger.entity.LoanType;
import com.sideproject.stockledger.entity.OnboardingStep;
import com.sideproject.stockledger.entity.RepaymentMethod;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;

/** 第一次使用引導的進度與轉址（設計文件 2026-10-25-onboarding 5、6）。 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class OnboardingServiceTest {

	@Autowired
	private OnboardingService service;

	@Autowired
	private CashAccountService accounts;

	@Autowired
	private TradeService trades;

	@Autowired
	private LoanService loans;

	@Autowired
	private MoneyFormatter money;

	@Autowired
	private CashMovementService movements;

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
		createIfMissing("ob-amy");
		createIfMissing("ob-ben");
		jdbc.update("UPDATE app_user SET onboarding_step = 'WELCOME' WHERE username IN ('ob-amy', 'ob-ben')");
		loginAs("ob-amy");
	}

	@AfterEach
	void logout() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void newUserStartsAtWelcome() {
		assertThat(service.currentStep()).isEqualTo(OnboardingStep.WELCOME);
		assertThat(service.done()).isFalse();
	}

	/** 進度只往前：回到前面的頁面不會把進度改小。 */
	@Test
	void reachOnlyMovesForward() {
		service.reach(OnboardingStep.LOANS);
		service.reach(OnboardingStep.ACCOUNTS);

		assertThat(service.currentStep()).isEqualTo(OnboardingStep.LOANS);
	}

	@Test
	void finishMarksDone() {
		service.finish();

		assertThat(service.done()).isTrue();
		assertThat(service.currentStep()).isEqualTo(OnboardingStep.DONE);
	}

	@Test
	void progressIsPerUser() {
		service.reach(OnboardingStep.STOCKS);

		loginAs("ob-ben");

		assertThat(service.currentStep()).isEqualTo(OnboardingStep.WELCOME);
	}

	@Test
	void urlOfEachStep() {
		assertThat(service.urlOf(OnboardingStep.WELCOME)).isEqualTo("/welcome");
		assertThat(service.urlOf(OnboardingStep.ACCOUNTS)).isEqualTo("/welcome/accounts");
		assertThat(service.urlOf(OnboardingStep.LOANS)).isEqualTo("/welcome/loans");
		assertThat(service.urlOf(OnboardingStep.STOCKS)).isEqualTo("/welcome/stocks");
		assertThat(service.urlOf(OnboardingStep.COLLATERAL)).isEqualTo("/welcome/done"); // DR-063
		assertThat(service.urlOf(OnboardingStep.DONE)).isEqualTo("/");
	}

	@Test
	void summaryOfNewUserIsZero() {
		assertThat(service.summary()).isEqualTo(new OnboardingSummary(0, 0, 0));
	}

	/** 帳戶數、借款數、有持股的檔數；別人的資料不算。 */
	@Test
	void summaryCounts() {
		Long settlement = accounts.create(new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券")).getId();
		accounts.create(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台銀"));
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('0056', '元大高股息', "
				+ "'ETF', 4, NOW())");
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('0050', '元大台灣50', "
				+ "'ETF', 2, NOW())");
		LocalDate today = LocalDate.now(clock);
		trades.create(buy("0056", today, settlement));
		trades.create(buy("0056", today, settlement));
		trades.create(buy("0050", today, settlement));
		loginAs("ob-ben");
		accounts.create(new CashAccountForm("別人的戶", CashAccountType.SETTLEMENT, "元大證券"));

		loginAs("ob-amy");
		assertThat(service.summary()).isEqualTo(new OnboardingSummary(2, 0, 2));
	}

	/** 確認區塊的欄位：照樣稿的欄位名稱，沒填的是空字串（畫面顯示「（沒填）」）。 */
	@Test
	void rowsForAccount() {
		LocalDate today = LocalDate.now(clock);

		assertThat(service.rowsFor(new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券"),
				new OpeningForm(today, new BigDecimal("50000"))))
			.containsExactly(new ConfirmRow("名稱", "玉山交割戶"), new ConfirmRow("類型", "證券交割戶"),
					new ConfirmRow("銀行或券商", "玉山證券"), new ConfirmRow("現在的餘額", "50,000"),
					new ConfirmRow("餘額日期", today.toString()));
		assertThat(service.rowsFor(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, ""), null))
			.contains(new ConfirmRow("銀行或券商", ""), new ConfirmRow("現在的餘額", ""), new ConfirmRow("餘額日期", ""));
	}

	/** 還款方式顯示中文、往來帳戶顯示名稱、質押顯示是／否；只列這個還款方式用得到的欄位。 */
	@Test
	void rowsForLoan() {
		Long account = accounts.create(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台銀")).getId();
		LocalDate start = LocalDate.of(2026, 7, 28);

		List<ConfirmRow> monthly = service.rowsFor(new LoanForm("土銀信貸", LoanType.CREDIT, "土地銀行", LoanOrigin.NEW,
				null, start, new BigDecimal("100000"), new BigDecimal("4"), null, account, 1, 84, null, null,
				RepaymentMethod.MONTHLY_FIXED, new BigDecimal("1367"), null, List.of(), null, null));
		assertThat(monthly).containsExactly(new ConfirmRow("名稱", "土銀信貸"), new ConfirmRow("銀行", "土地銀行"),
				new ConfirmRow("還款方式", "每月固定還款"), new ConfirmRow("股票質押", "否"),
				new ConfirmRow("撥款日", "2026-07-28"), new ConfirmRow("借款金額", "100,000"),
				new ConfirmRow("年利率（%）", "4"), new ConfirmRow("每月扣款金額", "1,367"),
				new ConfirmRow("每月扣款日", "1"), new ConfirmRow("總期數", "84"), new ConfirmRow("往來帳戶", "台銀活存"),
				new ConfirmRow("開辦費、手續費", ""));

		List<ConfirmRow> pledge = service.rowsFor(new LoanForm("玉山質押", LoanType.PLEDGE, "玉山銀行", LoanOrigin.NEW,
				null, start, new BigDecimal("300000"), new BigDecimal("2.55"), null, null, 5, null, null,
				start.plusYears(1), RepaymentMethod.INTEREST_ONLY, null, new BigDecimal("3000"), List.of(), null, null));
		assertThat(pledge).containsExactly(new ConfirmRow("名稱", "玉山質押"), new ConfirmRow("銀行", "玉山銀行"),
				new ConfirmRow("還款方式", "每月繳息、到期還本"), new ConfirmRow("股票質押", "是"),
				new ConfirmRow("撥款日", "2026-07-28"), new ConfirmRow("借款金額", "300,000"),
				new ConfirmRow("年利率（%）", "2.55"), new ConfirmRow("每月繳息日", "5"),
				new ConfirmRow("到期日", "2027-07-28"), new ConfirmRow("往來帳戶", ""),
				new ConfirmRow("開辦費、手續費", "3,000"));
	}

	/** 股票：一次買進列交割戶；目前持有不列；資金來源顯示借款名稱，沒選是「自己的錢」。 */
	@Test
	void rowsForTrade() {
		Long settlement = accounts.create(new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券")).getId();
		LocalDate day = LocalDate.of(2026, 3, 12);

		assertThat(service.rowsFor(new TradeForm(TradeType.BUY, day, "0050", settlement, 1000L, new BigDecimal("73.50"),
				null, null, null, List.of())))
			.containsExactly(new ConfirmRow("股票代號", "0050"), new ConfirmRow("記法", "一次買進"),
					new ConfirmRow("日期", "2026-03-12"), new ConfirmRow("股數", "1,000"), new ConfirmRow("價格", "73.5"),
					new ConfirmRow("交割戶", "玉山交割戶"), new ConfirmRow("資金來源", "自己的錢"));
		assertThat(service.rowsFor(new TradeForm(TradeType.OPENING, day, "", null, null, null, null, null, null,
				List.of())))
			.containsExactly(new ConfirmRow("股票代號", ""), new ConfirmRow("記法", "目前持有"),
					new ConfirmRow("日期", "2026-03-12"), new ConfirmRow("股數", ""), new ConfirmRow("價格", ""),
					new ConfirmRow("資金來源", "自己的錢"));
	}

	/** 借款預覽的提醒：到期日已過、合約月付金和銀行扣款差很多。 */
	@Test
	void loanWarnings() {
		Long account = accounts.create(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台銀")).getId();
		LocalDate today = LocalDate.now(clock);

		assertThat(service.loanWarnings(new LoanForm("玉山質押", LoanType.PLEDGE, "玉山銀行", LoanOrigin.NEW, null,
				today.minusYears(2), new BigDecimal("300000"), new BigDecimal("2.5"), null, account, null, null, null,
				today.minusDays(1), RepaymentMethod.BULLET, null, null, List.of(), null, null)))
			.singleElement()
			.asString()
			.contains("已經過了");
		assertThat(service.loanWarnings(new LoanForm("土銀信貸", LoanType.CREDIT, "土地銀行", LoanOrigin.NEW, null,
				today.minusDays(3), new BigDecimal("100000"), new BigDecimal("4"), null, account, 1, 84, null, null,
				RepaymentMethod.MONTHLY_FIXED, new BigDecimal("1500"), null, List.of(), null, null)))
			.singleElement()
			.asString()
			.contains("和銀行扣款 1,500");
	}

	// ---------- 帳戶這一步（Task 4） ----------

	/** 帳戶和初始現金餘額在同一個交易裡建立；沒填餘額只建帳戶。 */
	@Test
	void addAccountWithOpeningBalance() {
		LocalDate today = LocalDate.now(clock);

		CashAccount account = service.addAccount(new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券"),
				new OpeningForm(today, new BigDecimal("50000")));
		service.addAccount(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台銀"), null);

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_account", Integer.class)).isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_movement WHERE type = 'OPENING' AND account_id = ? "
				+ "AND amount = 50000 AND movement_date = ?", Integer.class, account.getId(), today)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_movement", Integer.class)).isEqualTo(1);
	}

	/** 餘額不合規則（負數）時帳戶也不會建立：兩筆在同一個交易，不會留下沒有餘額的半套資料。 */
	@Test
	void addAccountRollsBackWhenOpeningInvalid() {
		assertThatThrownBy(() -> service.addAccount(
				new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券"),
				new OpeningForm(LocalDate.now(clock), new BigDecimal("-1"))))
			.isInstanceOf(CashValidationException.class);

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_account", Integer.class)).isZero();
	}

	/** 修改：帳戶照現有的 update；已有初始現金餘額就修改（原因「第一次使用引導修改」），沒有就新增。 */
	@Test
	void editAccountInWizard() {
		LocalDate today = LocalDate.now(clock);
		Long withOpening = service.addAccount(new CashAccountForm("玉山", CashAccountType.SETTLEMENT, "玉山證券"),
				new OpeningForm(today, new BigDecimal("50000"))).getId();
		Long without = service.addAccount(new CashAccountForm("台銀", CashAccountType.BANK_DEMAND, "台銀"), null).getId();

		service.editAccount(withOpening, new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券"),
				new OpeningForm(today, new BigDecimal("60000")));
		service.editAccount(without, new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台灣銀行"),
				new OpeningForm(today, new BigDecimal("1000")));

		assertThat(accounts.getMine(withOpening).getName()).isEqualTo("玉山交割戶");
		assertThat(accounts.getMine(without).getInstitution()).isEqualTo("台灣銀行");
		assertThat(jdbc.queryForObject("SELECT amount FROM cash_movement WHERE account_id = ? AND type = 'OPENING'",
				BigDecimal.class, withOpening)).isEqualByComparingTo("60000");
		assertThat(jdbc.queryForObject("SELECT amount FROM cash_movement WHERE account_id = ? AND type = 'OPENING'",
				BigDecimal.class, without)).isEqualByComparingTo("1000");
		assertThat(jdbc.queryForList("SELECT DISTINCT reason FROM cash_movement_revision", String.class))
			.containsExactly("第一次使用引導修改");
	}

	/** 「儲存修改」什麼都沒改：不寫修改紀錄。 */
	@Test
	void editWithoutChangesWritesNoRevision() {
		LocalDate day = LocalDate.now(clock).minusDays(3);
		CashAccountForm form = new CashAccountForm("玉山", CashAccountType.SETTLEMENT, "玉山證券");
		Long id = service.addAccount(form, new OpeningForm(day, new BigDecimal("50000"))).getId();

		service.editAccount(id, form, new OpeningForm(day, new BigDecimal("50000.00")));

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_movement_revision", Integer.class)).isZero();
	}

	/** 修改時的預覽和存檔一樣：初始現金餘額日期不能晚於帳戶裡已經有的異動。 */
	@Test
	void editPreviewChecksEarlierMovements() {
		LocalDate today = LocalDate.now(clock);
		CashAccountForm form = new CashAccountForm("玉山", CashAccountType.SETTLEMENT, "玉山證券");
		Long id = service.addAccount(form, new OpeningForm(today.minusDays(10), new BigDecimal("1000"))).getId();
		movements.record(new CashMovementForm(CashMovementType.DEPOSIT, today.minusDays(5), null, id,
				new BigDecimal("100"), null));
		OpeningForm later = new OpeningForm(today.minusDays(2), new BigDecimal("1000"));

		assertThat(service.accountErrors(id, form, later)).singleElement().asString().contains("已經有異動");
		assertThatThrownBy(() -> service.editAccount(id, form, later)).hasMessageContaining("已經有異動");
		assertThat(service.accountErrors(id, form, new OpeningForm(today.minusDays(6), new BigDecimal("1000"))))
			.isEmpty();
	}

	/** 已經有初始現金餘額卻把餘額清空：不能存，免得確認畫面寫「（沒填）」但資料庫還留著舊的餘額。 */
	@Test
	void editCannotClearOpening() {
		Long id = service.addAccount(new CashAccountForm("玉山", CashAccountType.SETTLEMENT, "玉山證券"),
				new OpeningForm(LocalDate.now(clock), new BigDecimal("50000"))).getId();
		CashAccountForm form = new CashAccountForm("玉山", CashAccountType.SETTLEMENT, "玉山證券");

		assertThat(service.accountErrors(id, form, null)).containsExactly(OnboardingService.OPENING_CANNOT_CLEAR);
		assertThatThrownBy(() -> service.editAccount(id, form, null)).hasMessage(OnboardingService.OPENING_CANNOT_CLEAR);
	}

	/** 預覽的檢查：名稱重複（修改時排除自己）、餘額規則，訊息和存檔時一樣。 */
	@Test
	void accountErrorsMatchSave() {
		Long id = service.addAccount(new CashAccountForm("玉山", CashAccountType.SETTLEMENT, "玉山證券"), null).getId();
		LocalDate today = LocalDate.now(clock);

		assertThat(service.accountErrors(null, new CashAccountForm("玉山", CashAccountType.SETTLEMENT, "x"), null))
			.containsExactly("帳戶名稱已存在");
		assertThat(service.accountErrors(id, new CashAccountForm("玉山", CashAccountType.SETTLEMENT, "x"), null))
			.isEmpty();
		assertThat(service.accountErrors(null, new CashAccountForm("台銀", CashAccountType.BANK_DEMAND, "台銀"),
				new OpeningForm(today, new BigDecimal("-5"))))
			.containsExactly("初始現金餘額不能是負數");
		assertThat(service.accountErrors(null, new CashAccountForm("台銀", CashAccountType.BANK_DEMAND, "台銀"),
				new OpeningForm(null, new BigDecimal("5"))))
			.containsExactly("請選擇日期");
	}

	/** 已儲存清單「名稱（類型）」；至少一個證券交割戶才能往下走；別人的帳戶不算。 */
	@Test
	void savedAccountsAndSettlementCheck() {
		loginAs("ob-ben");
		accounts.create(new CashAccountForm("別人的戶", CashAccountType.SETTLEMENT, "元大證券"));
		loginAs("ob-amy");
		assertThat(service.hasSettlementAccount()).isFalse();

		Long bank = accounts.create(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台銀")).getId();
		assertThat(service.hasSettlementAccount()).isFalse();
		Long settlement = accounts.create(new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券")).getId();

		assertThat(service.hasSettlementAccount()).isTrue();
		// DR-057：清單寫出餘額，沒設定初始現金餘額寫「沒填餘額」
		assertThat(service.savedAccounts()).containsExactly(new SavedRow(bank, "台銀活存（銀行活存）　沒填餘額"),
				new SavedRow(settlement, "玉山交割戶（證券交割戶）　沒填餘額"));
	}

	// ---------- 借款確認畫面：系統算出來的數字（DR-064） ----------

	/**
	 * 每月固定還款：試算列出已扣幾期、剩餘本金、下次扣款（本金、利息），而且什麼都沒留下；
	 * 真的存檔後，資金來源頁的數字和試算的一樣。
	 */
	@Test
	void loanFiguresForMonthlyFixedMatchSavedLoanAndLeaveNothing() {
		Long account = accounts.create(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台銀")).getId();
		LocalDate today = LocalDate.now(clock);
		LoanForm form = new LoanForm("土銀信貸", LoanType.CREDIT, "土地銀行", LoanOrigin.NEW, null,
				today.minusMonths(8), new BigDecimal("400000"), new BigDecimal("2.145"), null, account,
				26, 84, null, null, RepaymentMethod.MONTHLY_FIXED, new BigDecimal("5133"), null,
				List.of(), null, null);

		LoanFigures figures = service.loanFigures(null, form);

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loan", Integer.class)).isZero();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_movement WHERE loan_id IS NOT NULL", Integer.class))
			.isZero();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM rate_setting WHERE loan_id IS NOT NULL", Integer.class))
			.isZero();
		assertThat(figures.warnings()).isEmpty();
		assertThat(figures.rows()).extracting(ConfirmRow::label)
			.containsExactly("到今天已扣", "到今天剩餘本金", "下次扣款");

		service.addLoan(form);
		LoanCard card = loans.fundingView().loans().get(0);
		int posted = jdbc.queryForObject("SELECT COUNT(*) FROM cash_movement WHERE type = 'LOAN_PRINCIPAL'",
				Integer.class);
		assertThat(posted).isPositive();
		assertThat(figures.rows()).containsExactly(new ConfirmRow("到今天已扣", posted + " 期（共 84 期）"),
				new ConfirmRow("到今天剩餘本金", money.plain(card.remaining())),
				new ConfirmRow("下次扣款", card.nextDue() + "　5,133（本金 "
						+ money.plain(new BigDecimal("5133").subtract(InstallmentCalculator
							.monthlyInterest(card.remaining(), new BigDecimal("0.02145"))))
						+ "、利息 " + money.plain(InstallmentCalculator.monthlyInterest(card.remaining(),
								new BigDecimal("0.02145")))
						+ "）"));
	}

	/**
	 * 到期一次還本金＋利息的股票質押（擔保用「還沒記在系統裡的質押股票」記）：列剩餘本金、應計利息、到期要還，
	 * 每檔擔保股票的市值與維持率；低於提醒線有紅字提醒。沒有收盤價的那檔寫「股價未更新」。
	 */
	@Test
	void loanFiguresForPledgeShowCollateralAndMaintenance() {
		Long account = accounts.create(new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券")).getId();
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('0050', '元大台灣50', "
				+ "'ETF', 2, NOW())");
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('0056', '元大高股息', "
				+ "'ETF', 4, NOW())");
		LocalDate today = LocalDate.now(clock);
		jdbc.update("INSERT INTO stock_price (stock_id, trade_date, close_price) SELECT id, ?, 70 FROM stock "
				+ "WHERE code = '0050'", today.minusDays(1));
		LocalDate start = today.minusDays(100);
		LoanForm form = new LoanForm("玉山質押", LoanType.PLEDGE, "玉山銀行", LoanOrigin.NEW, null, start,
				new BigDecimal("300000"), new BigDecimal("2.5"), null, account, null, null, null, today.plusDays(265),
				RepaymentMethod.BULLET, null, null, List.of(), null, null,
				List.of(new NewPledgeLine("0050", 5000L, start, new BigDecimal("60"), null),
						new NewPledgeLine("0056", 1000L, start, new BigDecimal("30"), null)));

		LoanFigures figures = service.loanFigures(null, form);

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loan", Integer.class)).isZero();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade", Integer.class)).isZero();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pledge_collateral", Integer.class)).isZero();
		// 300,000 × 2.5% × 100 天 ÷ 365 ＝ 2,054.79 → 無條件進位 2,055；到期 365 天 ＝ 7,500
		assertThat(figures.rows()).containsExactly(new ConfirmRow("到今天剩餘本金", "300,000"),
				new ConfirmRow("到今天應計利息", "2,055"),
				new ConfirmRow("到期要還（估計，本金＋利息）", today.plusDays(265) + "　307,500（還有 265 天）"),
				new ConfirmRow("擔保 0050 元大台灣50", "5,000 股　市值 350,000"),
				new ConfirmRow("擔保 0056 元大高股息", "1,000 股　股價未更新"),
				new ConfirmRow("維持率", "116.67%（提醒線 150%、追繳線 130%）"));
		assertThat(figures.warnings()).containsExactly("維持率 116.67% 低於追繳線 130%，請和券商 App 對照");
	}

	// ---------- 銀行 App 的剩餘本金（DR-065） ----------

	/** 土銀那種每月固定還款：撥款 8 個月前、每月 26 日扣 5,133。bank 是「銀行 App 的剩餘本金」（null＝沒填）。 */
	private LoanForm monthlyLoan(Long account, BigDecimal bank) {
		LocalDate today = LocalDate.now(clock);
		return new LoanForm("土銀信貸", LoanType.CREDIT, "土地銀行", LoanOrigin.NEW, null, today.minusMonths(8),
				new BigDecimal("400000"), new BigDecimal("2.145"), null, account, 26, 84, null, null,
				RepaymentMethod.MONTHLY_FIXED, new BigDecimal("5133"), null, List.of(), null, null, List.of(), bank);
	}

	/** 最近一期（自動記的期數裡月份最大的）還本與利息：[本金, 利息]。 */
	private List<BigDecimal> latestPeriod(Long loan) {
		return jdbc.queryForList("SELECT amount FROM cash_movement WHERE loan_id = ? AND voided = FALSE AND period = "
				+ "(SELECT MAX(period) FROM cash_movement WHERE loan_id = ? AND type = 'LOAN_PRINCIPAL') "
				+ "AND type IN ('LOAN_PRINCIPAL', 'LOAN_INTEREST') ORDER BY type", BigDecimal.class, loan, loan);
	}

	/**
	 * 新增時填了銀行 App 的剩餘本金（比系統算的少 6 元）：確認畫面照銀行的數字並寫出差額，不留下資料；
	 * 存檔後最近一期本金 ＋6、利息 −6（扣款總額不變），兩筆修改紀錄原因「照銀行剩餘本金校正」，剩餘本金等於銀行的。
	 */
	@Test
	void bankRemainingAlignsLatestPeriodOnCreate() {
		Long account = accounts.create(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台銀")).getId();
		LoanPreview system = loans.previewLoan(null, monthlyLoan(account, null));
		BigDecimal computed = system.card().remaining();
		BigDecimal bank = computed.subtract(new BigDecimal("6"));

		LoanFigures figures = service.loanFigures(null, monthlyLoan(account, bank));

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loan", Integer.class)).isZero();
		assertThat(figures.errors()).isEmpty();
		assertThat(figures.rows()).contains(new ConfirmRow("到今天剩餘本金", money.plain(bank) + "（照銀行 App；系統原本算 "
				+ money.plain(computed) + "，差 6 元調到 " + YearMonth.from(system.card().nextDue()).minusMonths(1)
				+ " 那一期）"));

		Long loan = service.addLoan(monthlyLoan(account, bank)).getId();
		assertThat(loans.fundingView().loans().get(0).remaining()).isEqualByComparingTo(bank);
		List<BigDecimal> latest = latestPeriod(loan);
		assertThat(latest.get(0).add(latest.get(1))).isEqualByComparingTo("5133");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_movement_revision WHERE reason = ?", Integer.class,
				LoanService.BANK_ALIGN_REASON)).isEqualTo(2);
	}

	/** 修改已儲存的借款時填（土銀的情況）：同樣校正；再存一次同樣的數字什麼都不改。沒填不動。 */
	@Test
	void bankRemainingAlignsOnEditAndIsIdempotent() {
		Long account = accounts.create(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台銀")).getId();
		Long loan = service.addLoan(monthlyLoan(account, null)).getId();
		BigDecimal computed = loans.fundingView().loans().get(0).remaining();
		List<BigDecimal> before = latestPeriod(loan);
		BigDecimal bank = computed.add(new BigDecimal("3"));

		service.editLoan(loan, monthlyLoan(account, bank), false);
		service.editLoan(loan, monthlyLoan(account, bank), false);
		service.editLoan(loan, monthlyLoan(account, null), false);

		assertThat(loans.fundingView().loans().get(0).remaining()).isEqualByComparingTo(bank);
		List<BigDecimal> after = latestPeriod(loan);
		assertThat(after.get(0)).isEqualByComparingTo(before.get(0).add(new BigDecimal("3"))); // LOAN_INTEREST
		assertThat(after.get(1)).isEqualByComparingTo(before.get(1).subtract(new BigDecimal("3"))); // LOAN_PRINCIPAL
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_movement_revision WHERE reason = ?", Integer.class,
				LoanService.BANK_ALIGN_REASON)).isEqualTo(2);
	}

	/** 差太多（最近一期的利息不夠減）：確認畫面列成錯誤，存檔也擋下。 */
	@Test
	void bankRemainingTooFarIsRejected() {
		Long account = accounts.create(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台銀")).getId();
		BigDecimal computed = loans.previewLoan(null, monthlyLoan(account, null)).card().remaining();
		BigDecimal bank = computed.subtract(new BigDecimal("1000"));

		LoanFigures figures = service.loanFigures(null, monthlyLoan(account, bank));

		assertThat(figures.errors()).singleElement().asString().contains("差 1,000 元").contains("請確認");
		assertThatThrownBy(() -> service.addLoan(monthlyLoan(account, bank)))
			.isInstanceOf(LoanValidationException.class);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loan", Integer.class)).isZero();
	}

	/** 還沒扣過任何一期：剩餘本金應該就是借款金額，填了不一樣的數字擋下。 */
	@Test
	void bankRemainingBeforeFirstPaymentIsRejected() {
		Long account = accounts.create(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台銀")).getId();
		LocalDate today = LocalDate.now(clock);
		LoanForm form = new LoanForm("土銀信貸", LoanType.CREDIT, "土地銀行", LoanOrigin.NEW, null, today.minusDays(1),
				new BigDecimal("400000"), new BigDecimal("2.145"), null, account, today.plusDays(10).getDayOfMonth(),
				84, null, null, RepaymentMethod.MONTHLY_FIXED, new BigDecimal("5133"), null, List.of(), null, null,
				List.of(), new BigDecimal("399000"));

		assertThat(service.loanFigures(null, form).errors()).singleElement().asString().contains("還沒扣過");
	}

	/** 表單不合規則（沒填借款金額）：試算不出來就不顯示，也不留下任何資料。 */
	@Test
	void loanFiguresEmptyWhenFormInvalid() {
		Long account = accounts.create(new CashAccountForm("台銀活存", CashAccountType.BANK_DEMAND, "台銀")).getId();
		LocalDate today = LocalDate.now(clock);
		LoanForm form = new LoanForm("土銀信貸", LoanType.CREDIT, "土地銀行", LoanOrigin.NEW, null,
				today.minusMonths(2), null, new BigDecimal("2.145"), null, account, 26, 84, null, null,
				RepaymentMethod.MONTHLY_FIXED, new BigDecimal("5133"), null, List.of(), null, null);

		assertThat(service.loanFigures(null, form).isEmpty()).isTrue();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loan", Integer.class)).isZero();
	}

	// ---------- 引導沒有擔保這一步（DR-063） ----------

	/** 完成頁對帳表的質押那一列：寫出擔保股票，「改擔保」連到資金來源頁那張借款卡片。 */
	@Test
	void doneCheckLinksCollateralToFundingCard() {
		Pledged p = pledgedWithStocks();
		loans.setCollateral(p.loan(), "0050", 2000L);
		DoneCheck row = service.doneChecks()
			.stream()
			.filter(c -> c.item().equals("玉山質押"))
			.findFirst()
			.orElseThrow();
		assertThat(row.value()).contains("擔保 0050 2,000 股");
		assertThat(row.links()).contains(new DoneCheck.Link("改擔保", "/funding#loan-" + p.loan()));
	}


	/**
	 * 設定頁「我的期初資料」（G4，DR-089）：引導完成後也看得到同一張對帳表，連結改成一般頁面
	 * （引導的網址完成後就進不去了）。
	 */
	@Test
	void openingChecksLinkToRegularPages() {
		Pledged p = pledgedWithStocks();
		loans.setCollateral(p.loan(), "0050", 2000L);

		List<DoneCheck> rows = service.openingChecks();

		assertThat(rows).filteredOn(c -> c.group().equals("帳戶")).allSatisfy(
				c -> assertThat(c.links()).containsExactly(new DoneCheck.Link("去總資產頁改", "/assets")));
		assertThat(rows).filteredOn(c -> c.item().equals("玉山質押")).singleElement().satisfies(
				c -> assertThat(c.links()).containsExactly(new DoneCheck.Link("去資金來源頁改", "/funding#loan-" + p.loan())));
		assertThat(rows).filteredOn(c -> c.group().equals("股票")).allSatisfy(
				c -> assertThat(c.links()).containsExactly(new DoneCheck.Link("去股票頁改", "/stocks")));
		assertThat(rows).flatMap(DoneCheck::links).noneMatch(l -> l.url().startsWith("/welcome"));
	}

	private record Pledged(Long account, Long loan) {
	}

	/** 一個交割戶、一筆質押、持有 0050 2,000 股與 0056 1,000 股。 */
	private Pledged pledgedWithStocks() {
		Long settlement = accounts.create(new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券")).getId();
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('0050', '元大台灣50', "
				+ "'ETF', 2, NOW())");
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('0056', '元大高股息', "
				+ "'ETF', 4, NOW())");
		LocalDate today = LocalDate.now(clock);
		trades.create(buy("0050", today.minusDays(5), settlement));
		trades.create(buy("0050", today.minusDays(4), settlement));
		trades.create(buy("0056", today.minusDays(3), settlement));
		Long loan = service.addLoan(pledge("玉山質押", settlement)).getId();
		return new Pledged(settlement, loan);
	}

	private LoanForm pledge(String name, Long account) {
		LocalDate today = LocalDate.now(clock);
		return new LoanForm(name, LoanType.PLEDGE, "玉山銀行", LoanOrigin.NEW, null, today.minusDays(60),
				new BigDecimal("500000"), new BigDecimal("2.5"), null, account, null, null, null, today.plusDays(300),
				RepaymentMethod.BULLET, null, null, List.of(), null, null);
	}

	private TradeForm buy(String code, LocalDate date, Long account) {
		return new TradeForm(TradeType.BUY, date, code, account, 1000L, new BigDecimal("50"), null, null, null,
				List.of());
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
