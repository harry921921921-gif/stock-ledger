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

import com.sideproject.stockledger.dto.DividendOutlook;
import com.sideproject.stockledger.dto.HoldingRow;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.CashAccountType;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;

/**
 * 持股的配息展開列（DR-093）：一年配幾次（系統數或手動取代）、下次配息與預估入帳、最近除息。
 * 0056 持有 15,000 股，過去 12 個月除息 4 次；下次每股 1.72：應領 25,800、二代健保 544 → 約 25,256。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class DividendOutlookTest {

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
		createIfMissing("do-amy");
		loginAs("do-amy");
		today = LocalDate.now(clock);
		accounts.create(new CashAccountForm("玉山交割戶", CashAccountType.SETTLEMENT, "玉山證券"));
		jdbc.update("INSERT INTO stock (code, name, kind, updated_at) VALUES ('0056', '元大高股息', 'ETF', NOW())");
		etf = jdbc.queryForObject("SELECT id FROM stock WHERE code = '0056'", Long.class);
		service.create(new TradeForm(TradeType.OPENING, today.minusYears(2), "0056", null, 15000L,
				new BigDecimal("33"), null, null, null, List.of()));
		dividend(today.minusMonths(14), "1.07", today.minusMonths(14).plusDays(20));
		dividend(today.minusMonths(11), "0.866", today.minusMonths(11).plusDays(20));
		dividend(today.minusMonths(8), "1.0", today.minusMonths(8).plusDays(20));
		dividend(today.minusMonths(5), "1.35", today.minusMonths(5).plusDays(20));
		dividend(today.minusMonths(2), "1.72", today.minusMonths(2).plusDays(20));
	}

	@AfterEach
	void logout() {
		SecurityContextHolder.clearContext();
	}

	private void dividend(LocalDate exDate, String cash, LocalDate payDate) {
		jdbc.update("INSERT INTO dividend (stock_id, ex_date, cash_per_share, pay_date, updated_at) VALUES (?, ?, ?, ?, NOW())",
				etf, exDate, cash == null ? null : new BigDecimal(cash), payDate);
	}

	private HoldingRow holding() {
		return service.view().holdings().getFirst();
	}

	/** 沒有手動設定：系統數過去 12 個月 4 次；預估年配息＝最近一次 1.72 × 4 × 15,000。 */
	@Test
	void timesPerYearCountedBySystem() {
		HoldingRow h = holding();
		assertThat(h.dividendsPerYear()).isEqualTo(4);
		assertThat(h.annualDividend()).isEqualByComparingTo("103200");
		assertThat(h.outlook().manualTimes()).isFalse();
		assertThat(h.outlook().timesSource()).isEqualTo("系統數：過去 12 個月除息 4 次");
	}

	/** 管理者手動設定的次數取代系統數的。 */
	@Test
	void manualTimesOverrides() {
		jdbc.update("UPDATE stock SET dividends_per_year = 12 WHERE id = ?", etf);
		HoldingRow h = holding();
		assertThat(h.dividendsPerYear()).isEqualTo(12);
		assertThat(h.outlook().manualTimes()).isTrue();
		assertThat(h.outlook().manualSetting()).isEqualTo(12);
		assertThat(h.outlook().timesSource()).isEqualTo("手動設定（系統數 4 次）");
	}

	/** 下次配息：已公告、還沒發放；還沒除息就用今天的持股估，扣二代健保。 */
	@Test
	void nextPaymentEstimated() {
		dividend(today.plusDays(5), "1.72", today.plusDays(25));
		DividendOutlook.NextDividend next = holding().outlook().next();
		assertThat(next.payDate()).isEqualTo(today.plusDays(25));
		assertThat(next.exDate()).isEqualTo(today.plusDays(5));
		assertThat(next.perShare()).isEqualByComparingTo("1.72");
		assertThat(next.estimate()).isEqualByComparingTo("25256");
	}

	/** 發放日過了就不顯示（資料還在）；金額還沒公告就沒有預估金額。 */
	@Test
	void paidIsHiddenAndUnknownAmountHasNoEstimate() {
		assertThat(holding().outlook().next()).isNull();
		dividend(today.plusDays(5), null, today.plusDays(25));
		DividendOutlook.NextDividend next = holding().outlook().next();
		assertThat(next).isNull();
	}

	/** 資料不滿一年（最早一筆除息在一年內）要提示次數可能偏少。 */
	@Test
	void shortHistoryHinted() {
		jdbc.update("DELETE FROM dividend WHERE ex_date < ?", today.minusYears(1));
		assertThat(holding().outlook().timesSource()).isEqualTo("系統數：過去 12 個月除息 4 次（資料不滿一年）");
	}

	/** 最近除息：新的在前，最多 4 筆。 */
	@Test
	void recentDividends() {
		assertThat(holding().outlook().recent()).extracting(DividendOutlook.RecentDividend::perShare)
			.usingElementComparator(BigDecimal::compareTo)
			.containsExactly(new BigDecimal("1.72"), new BigDecimal("1.35"), new BigDecimal("1.0"), new BigDecimal("0.866"));
	}

	private void createIfMissing(String username) {
		if (!users.existsByUsername(username)) {
			users.save(AppUser.create(username, encoder.encode("password123"), username, Role.USER,
					LocalDateTime.now(clock)));
		}
	}

	private void loginAs(String username) {
		UserDetails details = userDetailsService.loadUserByUsername(username);
		SecurityContextHolder.getContext()
			.setAuthentication(new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities()));
	}

}
