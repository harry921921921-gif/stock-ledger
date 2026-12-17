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
import com.sideproject.stockledger.dto.TradeForm;
import com.sideproject.stockledger.dto.TradeRow;
import com.sideproject.stockledger.entity.ActualBasis;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.CashAccountType;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;

/**
 * 用實際金額取代系統算的數字，第 2 階段：交易的手續費、證交稅（DR-092）。
 * 系統算的手續費、證交稅照交易日的費率（V4 法定費率）算，測試只比對「和系統算的差多少」，不寫死費率。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class TradeActualTest {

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
		createIfMissing("ta-amy");
		createIfMissing("ta-ben");
		loginAs("ta-amy");
		today = LocalDate.now(clock);
		settlement = accounts.create(new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券")).getId();
		jdbc.update("INSERT INTO stock (code, name, kind, updated_at) VALUES ('2330', '台積電', 'STOCK', NOW())");
	}

	@AfterEach
	void logout() {
		SecurityContextHolder.clearContext();
	}

	/** 照系統算的記：標「系統算」，沒有差額。 */
	@Test
	void buyAtSystemFee() {
		Long id = buy();

		TradeRow row = row(id);
		assertThat(row.fee()).isEqualByComparingTo(row.systemFee());
		assertThat(row.systemTax()).isNull();
		assertThat(row.actual().confirmed()).isFalse();
		assertThat(row.actual().statusLabel()).isEqualTo("系統算");
		assertThat(row.actual().difference()).isNull();
	}

	/** 照對帳單改手續費：總成本、自動記的交割戶異動跟著改，標「實際 · 照券商對帳單」，金額與依據都寫修改紀錄。 */
	@Test
	void confirmBuyFee() {
		Long id = buy();
		BigDecimal system = row(id).systemFee();
		BigDecimal actual = system.subtract(new BigDecimal("20"));

		service.confirmTradeActual(id, actual, null, null, ActualBasis.STATEMENT, null);

		TradeRow row = row(id);
		assertThat(row.fee()).isEqualByComparingTo(actual);
		assertThat(row.amount()).isEqualByComparingTo(new BigDecimal("500000").add(actual));
		assertThat(row.actual().statusLabel()).isEqualTo("實際 · 照券商對帳單");
		assertThat(row.actual().difference()).isEqualByComparingTo("-20");
		assertThat(jdbc.queryForObject("SELECT amount FROM cash_movement WHERE trade_id = ?", BigDecimal.class, id))
			.isEqualByComparingTo(new BigDecimal("500000").add(actual));
		assertThat(revision(id, "fee")).isEqualTo("照券商對帳單");
		assertThat(revision(id, "actualBasis")).isEqualTo("照券商對帳單");
	}

	/** 改成一樣的數字也標「實際」：表示已經對過；金額沒變，只寫依據的修改紀錄。 */
	@Test
	void sameValueMarksChecked() {
		Long id = buy();

		service.confirmTradeActual(id, row(id).systemFee(), null, null, ActualBasis.STATEMENT, null);

		TradeRow row = row(id);
		assertThat(row.actual().confirmed()).isTrue();
		assertThat(row.actual().difference()).isNull();
		assertThat(revision(id, "actualBasis")).isEqualTo("照券商對帳單");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade_revision WHERE trade_id = ? AND field = 'fee'",
				Integer.class, id)).isZero();
	}

	/** 賣出：手續費、證交稅都改；實際入帳空白時照成交金額 − 手續費 − 證交稅。 */
	@Test
	void confirmSellFeeAndTax() {
		buy();
		Long sell = service.create(new TradeForm(TradeType.SELL, today, "2330", settlement, 1000L,
				new BigDecimal("520"), null, null, null, List.of())).getId();
		TradeRow before = row(sell);

		service.confirmTradeActual(sell, before.systemFee().subtract(BigDecimal.ONE), before.systemTax(), null,
				ActualBasis.STATEMENT, null);

		TradeRow row = row(sell);
		assertThat(row.sell()).isTrue();
		assertThat(row.actual().difference()).isEqualByComparingTo("-1");
		assertThat(row.amount()).isEqualByComparingTo(
				new BigDecimal("520000").subtract(row.fee()).subtract(row.tax()));
	}

	/** 改回系統算的：手續費、總成本回到系統算，不再標「實際」。 */
	@Test
	void revertToSystem() {
		Long id = buy();
		BigDecimal system = row(id).systemFee();
		service.confirmTradeActual(id, system.subtract(BigDecimal.TEN), null, null, ActualBasis.PASSBOOK, null);

		service.revertTradeActual(id);

		TradeRow row = row(id);
		assertThat(row.fee()).isEqualByComparingTo(system);
		assertThat(row.actual().confirmed()).isFalse();
		assertThat(row.actual().statusLabel()).isEqualTo("系統算");
	}

	/** 一般修改改了手續費：之前對過的依據不再成立，標回沒對過。 */
	@Test
	void plainEditClearsBasis() {
		Long id = buy();
		BigDecimal system = row(id).systemFee();
		service.confirmTradeActual(id, system, null, null, ActualBasis.STATEMENT, null);

		service.edit(id, new TradeForm(TradeType.BUY, today.minusDays(5), "2330", settlement, 1000L,
				new BigDecimal("500"), system.add(BigDecimal.ONE), null, null, List.of()), null);

		TradeRow row = row(id);
		assertThat(row.actual().confirmed()).isFalse();
		assertThat(row.actual().statusLabel()).isEqualTo("還沒對過");
		assertThat(row.actual().difference()).isEqualByComparingTo("1");
	}

	/** 選「其他」要寫原因；依據要選。 */
	@Test
	void basisRules() {
		Long id = buy();
		BigDecimal fee = row(id).systemFee();

		assertThatThrownBy(() -> service.confirmTradeActual(id, fee, null, null, null, null))
			.hasMessage("請選依據");
		assertThatThrownBy(() -> service.confirmTradeActual(id, fee, null, null, ActualBasis.OTHER, " "))
			.hasMessage("選「其他」要寫原因");
		assertThatThrownBy(() -> service.confirmTradeActual(id, null, null, null, ActualBasis.PASSBOOK, null))
			.hasMessage("請填手續費");
	}

	/** 別人的交易改不到。 */
	@Test
	void onlyMine() {
		Long id = buy();

		loginAs("ta-ben");
		assertThatThrownBy(() -> service.confirmTradeActual(id, BigDecimal.ONE, null, null, ActualBasis.PASSBOOK, null))
			.isInstanceOf(NotFoundException.class);
		assertThatThrownBy(() -> service.revertTradeActual(id)).isInstanceOf(NotFoundException.class);
	}

	/** 買 1,000 股、每股 500，手續費空白（照系統算）。 */
	private Long buy() {
		return service.create(new TradeForm(TradeType.BUY, today.minusDays(5), "2330", settlement, 1000L,
				new BigDecimal("500"), null, null, null, List.of())).getId();
	}

	private TradeRow row(Long id) {
		return service.view().trades().stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
	}

	private String revision(Long tradeId, String field) {
		return jdbc.queryForObject("SELECT reason FROM trade_revision WHERE trade_id = ? AND field = ? "
				+ "ORDER BY id DESC LIMIT 1", String.class, tradeId, field);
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
