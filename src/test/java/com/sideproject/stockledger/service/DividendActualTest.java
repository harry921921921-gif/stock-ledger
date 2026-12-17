package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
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
import com.sideproject.stockledger.dto.CashAccountForm;
import com.sideproject.stockledger.dto.DividendForm;
import com.sideproject.stockledger.dto.DividendRecordRow;
import com.sideproject.stockledger.dto.TradeForm;
import com.sideproject.stockledger.entity.ActualBasis;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.CashAccountType;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;

/**
 * 用實際金額取代系統算的數字，第 1 階段：配息紀錄（DR-092）。
 * 0056 持有 15,000 股、昨天除息每股 1.72：應領 25,800、二代健保 544 → 系統算 25,256。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class DividendActualTest {

	@Autowired
	private TradeService service;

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
	private Long settlement;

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
		createIfMissing("da-amy");
		createIfMissing("da-ben");
		loginAs("da-amy");
		today = LocalDate.now(clock);
		settlement = accounts.create(new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券")).getId();
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('0056', '元大高股息', "
				+ "'ETF', 4, NOW())");
		Long etf = jdbc.queryForObject("SELECT id FROM stock WHERE code = '0056'", Long.class);
		service.create(new TradeForm(TradeType.OPENING, today.minusDays(30), "0056", null, 15000L,
				new BigDecimal("33"), null, null, null, List.of()));
		jdbc.update("INSERT INTO dividend (stock_id, ex_date, cash_per_share, updated_at) VALUES (?, ?, 1.72, NOW())",
				etf, today.minusDays(1));
	}

	@AfterEach
	void logout() {
		SecurityContextHolder.clearContext();
	}

	/** 照系統算的金額記：還沒對過，標「系統算」，差額 0。 */
	@Test
	void sameAsSystemIsNotConfirmed() {
		record("25256");

		DividendRecordRow row = onlyRow();
		assertThat(row.stockLabel()).isEqualTo("0056 元大高股息");
		assertThat(row.amount()).isEqualByComparingTo("25256");
		assertThat(row.systemAmount()).isEqualByComparingTo("25256");
		assertThat(row.difference()).isEqualByComparingTo("0");
		assertThat(row.confirmed()).isFalse();
		assertThat(row.statusLabel()).isEqualTo("系統算");
	}

	/** 記的時候就填了和系統算不一樣的金額：那就是照存摺填的實際金額。 */
	@Test
	void differentAtRecordIsActual() {
		record("25257");

		DividendRecordRow row = onlyRow();
		assertThat(row.confirmed()).isTrue();
		assertThat(row.statusLabel()).isEqualTo("實際 · 照存摺");
		assertThat(row.difference()).isEqualByComparingTo("1");
	}

	/** 就地改成實際金額：金額、累計配息跟著變，寫修改紀錄（原因＝依據）。 */
	@Test
	void correctToActual() {
		Long id = record("25256");

		service.confirmDividend(id, new BigDecimal("25257"), ActualBasis.PASSBOOK, null);

		DividendRecordRow row = onlyRow();
		assertThat(row.amount()).isEqualByComparingTo("25257");
		assertThat(row.statusLabel()).isEqualTo("實際 · 照存摺");
		assertThat(row.difference()).isEqualByComparingTo("1");
		assertThat(service.view().holdings().get(0).dividends()).isEqualByComparingTo("25257");
		assertThat(jdbc.queryForObject("SELECT reason FROM cash_movement_revision WHERE field = 'amount'", String.class))
			.isEqualTo("照存摺");
	}

	/** 改成一樣的數字也標「實際」：表示已經對過（使用者 2026-12-16 決定）。 */
	@Test
	void sameValueMarksChecked() {
		Long id = record("25256");

		service.confirmDividend(id, new BigDecimal("25256"), ActualBasis.STATEMENT, null);

		DividendRecordRow row = onlyRow();
		assertThat(row.confirmed()).isTrue();
		assertThat(row.statusLabel()).isEqualTo("實際 · 照券商對帳單");
		assertThat(row.difference()).isEqualByComparingTo("0");
	}

	/** 沒對過、但金額和系統算的不一樣（以前用一般修改改過）：標「還沒對過」，不標「系統算」（DR-095）。 */
	@Test
	void differentButUncheckedIsNotSystem() {
		Long id = record("25256");
		jdbc.update("UPDATE cash_movement SET amount = 25000 WHERE id = ?", id);

		DividendRecordRow row = onlyRow();
		assertThat(row.confirmed()).isFalse();
		assertThat(row.statusLabel()).isEqualTo("還沒對過");
		assertThat(row.difference()).isEqualByComparingTo("-256");
	}

	/** 選「其他」要寫原因；原因進修改紀錄。 */
	@Test
	void otherNeedsReason() {
		Long id = record("25256");

		assertThatThrownBy(() -> service.confirmDividend(id, new BigDecimal("25300"), ActualBasis.OTHER, " "))
			.hasMessage("選「其他」要寫原因");
		service.confirmDividend(id, new BigDecimal("25300"), ActualBasis.OTHER, "券商補發");

		assertThat(onlyRow().statusLabel()).isEqualTo("實際 · 其他");
		assertThat(jdbc.queryForObject("SELECT reason FROM cash_movement_revision WHERE field = 'amount'", String.class))
			.isEqualTo("其他：券商補發");
	}

	/** 金額要是正整數。 */
	@Test
	void amountMustBeWholePositive() {
		Long id = record("25256");

		assertThatThrownBy(() -> service.confirmDividend(id, new BigDecimal("0"), ActualBasis.PASSBOOK, null))
			.hasMessageContaining("正整數");
		assertThatThrownBy(() -> service.confirmDividend(id, new BigDecimal("1.5"), ActualBasis.PASSBOOK, null))
			.hasMessageContaining("正整數");
	}

	/** 改回系統算的：金額回到系統算、不再標「實際」。 */
	@Test
	void revertToSystem() {
		Long id = record("25256");
		service.confirmDividend(id, new BigDecimal("25257"), ActualBasis.PASSBOOK, null);

		service.revertDividend(id);

		DividendRecordRow row = onlyRow();
		assertThat(row.amount()).isEqualByComparingTo("25256");
		assertThat(row.confirmed()).isFalse();
		assertThat(row.statusLabel()).isEqualTo("系統算");
	}

	/** 找不到除息資料：沒有系統算的數字，標「還沒對過」，不能改回系統算的。 */
	@Test
	void noExDividendData() {
		jdbc.update("DELETE FROM dividend");
		Long id = record("25256");

		DividendRecordRow row = onlyRow();
		assertThat(row.systemAmount()).isNull();
		assertThat(row.difference()).isNull();
		assertThat(row.statusLabel()).isEqualTo("還沒對過");
		assertThatThrownBy(() -> service.revertDividend(id)).hasMessageContaining("沒有系統算的金額");
	}

	/** 別人的配息看不到也改不到。 */
	@Test
	void onlyMine() {
		Long id = record("25256");

		loginAs("da-ben");
		assertThat(service.dividendRecords()).isEmpty();
		assertThatThrownBy(() -> service.confirmDividend(id, new BigDecimal("1"), ActualBasis.PASSBOOK, null))
			.isInstanceOf(NotFoundException.class);
	}

	private Long record(String amount) {
		return service.recordDividend(new DividendForm(today, settlement, "0056", new BigDecimal(amount),
				new BigDecimal("544"))).getId();
	}

	private DividendRecordRow onlyRow() {
		List<DividendRecordRow> rows = service.dividendRecords();
		assertThat(rows).hasSize(1);
		return rows.get(0);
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
