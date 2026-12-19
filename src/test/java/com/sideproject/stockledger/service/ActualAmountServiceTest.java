package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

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
import com.sideproject.stockledger.dto.ActualCell;
import com.sideproject.stockledger.dto.CashAccountForm;
import com.sideproject.stockledger.dto.CashMovementForm;
import com.sideproject.stockledger.entity.ActualBasis;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.CashAccountType;
import com.sideproject.stockledger.entity.CashMovementType;
import com.sideproject.stockledger.entity.Loan;
import com.sideproject.stockledger.entity.LoanOrigin;
import com.sideproject.stockledger.entity.LoanType;
import com.sideproject.stockledger.entity.RateSetting;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.repository.LoanRepository;
import com.sideproject.stockledger.repository.RateSettingRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;

/**
 * 用實際金額取代系統算的數字，第 2 階段：全部異動頁的借款還本、利息（DR-092）。
 * 既有信貸 40 萬、2.5%、剩 60 期，三個月前開始，每月 5 號扣款；記到今天為止的每一期。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class ActualAmountServiceTest {

	@Autowired
	private ActualAmountService service;

	@Autowired
	private LoanPostingService posting;

	@Autowired
	private CashMovementService movements;

	@Autowired
	private CashAccountService accounts;

	@Autowired
	private LoanRepository loans;

	@Autowired
	private RateSettingRepository rates;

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

	private Long amyId;
	private Long bank;
	private Loan loan;
	private LocalDate today;

	@BeforeEach
	void setUp() {
		jdbc.update("DELETE FROM cash_movement_revision");
		jdbc.update("DELETE FROM cash_movement");
		jdbc.update("DELETE FROM source_allocation");
		jdbc.update("DELETE FROM trade_revision");
		jdbc.update("DELETE FROM trade");
		jdbc.update("DELETE FROM pledge_collateral");
		jdbc.update("DELETE FROM rate_setting WHERE loan_id IS NOT NULL");
		jdbc.update("DELETE FROM loan");
		jdbc.update("DELETE FROM recurring_item");
		jdbc.update("DELETE FROM cash_account");
		amyId = createIfMissing("aa-amy");
		createIfMissing("aa-ben");
		loginAs("aa-amy");
		today = LocalDate.now(clock);
		bank = accounts.create(new CashAccountForm("土銀帳戶", CashAccountType.BANK_DEMAND, "土地銀行")).getId();
		LocalDate start = today.minusMonths(3).withDayOfMonth(1);
		loan = loans.save(Loan.create(amyId, "土銀信貸", LoanType.CREDIT, "土地銀行", new BigDecimal("400000"),
				LoanOrigin.EXISTING, start, new BigDecimal("400000"), null, bank, 5, 60,
				YearMonth.from(start).plusMonths(1), null, LocalDateTime.now(clock)));
		rates.save(RateSetting.loanRate(amyId, loan.getId(), new BigDecimal("0.025"), start, LocalDateTime.now(clock)));
		posting.postDue(loan, today);
	}

	@AfterEach
	void logout() {
		SecurityContextHolder.clearContext();
	}

	/** 自動記的每期：系統算的就是記的金額，標「系統算」，沒有差額。 */
	@Test
	void postedInstallmentsMatchSystem() {
		Map<Long, ActualCell> cells = service.cells(loanMovementIds());

		assertThat(cells).hasSize(loanMovementIds().size()).isNotEmpty();
		cells.forEach((id, cell) -> {
			assertThat(cell.systemAmount()).isEqualByComparingTo(amountOf(id));
			assertThat(cell.difference()).isNull();
			assertThat(cell.confirmed()).isFalse();
			assertThat(cell.statusLabel()).isEqualTo("系統算");
		});
	}

	/** 照銀行通知把利息改成實際扣款：標「實際 · 照銀行通知」、差額 +1；之後自動記帳和重算都不會蓋掉。 */
	@Test
	void confirmInterestSurvivesReposting() {
		Long interest = firstOf(CashMovementType.LOAN_INTEREST);
		BigDecimal system = amountOf(interest);

		service.confirm(interest, system.add(BigDecimal.ONE), ActualBasis.BANK_NOTICE, null);
		posting.postDue(loan, today);
		posting.recalculate(loan, today);

		ActualCell cell = service.cells(List.of(interest)).get(interest);
		assertThat(amountOf(interest)).isEqualByComparingTo(system.add(BigDecimal.ONE));
		assertThat(cell.systemAmount()).isEqualByComparingTo(system);
		assertThat(cell.difference()).isEqualByComparingTo("1");
		assertThat(cell.statusLabel()).isEqualTo("實際 · 照銀行通知");
		assertThat(jdbc.queryForObject("SELECT reason FROM cash_movement_revision WHERE cash_movement_id = ? "
				+ "AND field = 'amount'", String.class, interest)).isEqualTo("照銀行通知");
	}

	/** 改回系統算的：金額回到合約算的，不再標「實際」。 */
	@Test
	void revertToSystem() {
		Long principal = firstOf(CashMovementType.LOAN_PRINCIPAL);
		BigDecimal system = amountOf(principal);
		service.confirm(principal, system.subtract(BigDecimal.TEN), ActualBasis.PASSBOOK, null);

		service.revert(principal);

		ActualCell cell = service.cells(List.of(principal)).get(principal);
		assertThat(amountOf(principal)).isEqualByComparingTo(system);
		assertThat(cell.confirmed()).isFalse();
		assertThat(cell.statusLabel()).isEqualTo("系統算");
	}

	/** 自己填的存入、支出不用這個表單：不在結果裡，也不能改。 */
	@Test
	void depositIsNotActualEditable() {
		Long deposit = movements.record(new CashMovementForm(CashMovementType.DEPOSIT, today, null, bank,
				new BigDecimal("1000"), null)).getId();

		assertThat(service.cells(List.of(deposit))).isEmpty();
		assertThatThrownBy(() -> service.confirm(deposit, new BigDecimal("1001"), ActualBasis.PASSBOOK, null))
			.hasMessageContaining("不能改成實際金額");
	}

	/** 別人的紀錄看不到也改不到。 */
	@Test
	void onlyMine() {
		Long interest = firstOf(CashMovementType.LOAN_INTEREST);

		loginAs("aa-ben");
		assertThat(service.cells(List.of(interest))).isEmpty();
		assertThatThrownBy(() -> service.confirm(interest, new BigDecimal("1"), ActualBasis.PASSBOOK, null))
			.isInstanceOf(NotFoundException.class);
		assertThatThrownBy(() -> service.revert(interest)).isInstanceOf(NotFoundException.class);
	}

	private List<Long> loanMovementIds() {
		return jdbc.queryForList("SELECT id FROM cash_movement WHERE loan_id = ? AND voided = FALSE", Long.class,
				loan.getId());
	}

	private Long firstOf(CashMovementType type) {
		return jdbc.queryForObject("SELECT MIN(id) FROM cash_movement WHERE loan_id = ? AND type = ?", Long.class,
				loan.getId(), type.name());
	}

	private BigDecimal amountOf(Long id) {
		return jdbc.queryForObject("SELECT amount FROM cash_movement WHERE id = ?", BigDecimal.class, id);
	}

	private void loginAs(String username) {
		UserDetails details = userDetailsService.loadUserByUsername(username);
		SecurityContextHolder.getContext().setAuthentication(
				UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
	}

	private Long createIfMissing(String username) {
		if (!users.existsByUsername(username)) {
			users.save(AppUser.create(username, encoder.encode("password123"), username, Role.USER,
					LocalDateTime.now(clock)));
		}
		return users.findByUsername(username).orElseThrow().getId();
	}

}
