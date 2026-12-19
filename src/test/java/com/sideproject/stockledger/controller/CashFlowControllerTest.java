package com.sideproject.stockledger.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.dto.CashAccountForm;
import com.sideproject.stockledger.dto.LoanForm;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.CashAccountType;
import com.sideproject.stockledger.entity.LoanOrigin;
import com.sideproject.stockledger.entity.LoanType;
import com.sideproject.stockledger.entity.RepaymentMethod;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;
import com.sideproject.stockledger.dto.RecurringItemForm;
import com.sideproject.stockledger.entity.AmountMode;
import com.sideproject.stockledger.entity.RecurringCycle;
import com.sideproject.stockledger.entity.RecurringDirection;
import com.sideproject.stockledger.service.CashAccountService;
import com.sideproject.stockledger.service.RecurringItemService;
import com.sideproject.stockledger.service.LoanService;

/** 現金流頁（現金流設計文件第 7 節）與總覽的「最緊月份」小卡。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class CashFlowControllerTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private LoanService loans;

	@Autowired
	private CashAccountService accounts;

	@Autowired
	private RecurringItemService recurring;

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
		createIfMissing("cfc-amy");
		createIfMissing("cfc-ben");
		today = LocalDate.now(clock);
	}

	@AfterEach
	void clear() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void pageRenders() throws Exception {
		mvc.perform(get("/cashflow").with(user(details("cfc-amy"))))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("現金流")))
			.andExpect(content().string(containsString("12 個月合計")))
			.andExpect(content().string(containsString("今天以後")))
			.andExpect(content().string(containsString("href=\"/cashflow\"")));
	}

	/** 到期那個月要還本金、帳上沒錢：結餘是負的，標「不夠」，顏色用 cash-short（不是紅色）。 */
	@Test
	void shortMonthMarked() throws Exception {
		pledge("cfc-amy", "玉山質押");

		mvc.perform(get("/cashflow").with(user(details("cfc-amy"))))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("cash-short")))
			.andExpect(content().string(containsString("不夠")))
			.andExpect(content().string(containsString("玉山質押")));
	}

	@Test
	void emptyUserShowsZeros() throws Exception {
		mvc.perform(get("/cashflow").with(user(details("cfc-amy"))))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("配息是利息的")))
			.andExpect(content().string(containsString(">—<")))
			.andExpect(content().string(not(containsString("不夠"))));
	}

	@Test
	void otherUsersDataNotShown() throws Exception {
		pledge("cfc-ben", "別人的質押");

		mvc.perform(get("/cashflow").with(user(details("cfc-amy"))))
			.andExpect(status().isOk())
			.andExpect(content().string(not(containsString("別人的質押"))));
	}

	@Test
	void overviewLinksToCashflow() throws Exception {
		Long amy = users.findByUsername("cfc-amy").orElseThrow().getId();
		jdbc.update("UPDATE app_user SET onboarding_step = 'DONE' WHERE id = ?", amy);
		pledge("cfc-amy", "玉山質押");

		mvc.perform(get("/").with(user(details("cfc-amy"))))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("未來 12 個月最緊")))
			.andExpect(content().string(containsString("href=\"/cashflow\"")));
	}

	/** 沒有任何預計進出時，總覽不放最緊月份小卡。 */
	@Test
	void overviewHidesCardWhenNothingAhead() throws Exception {
		Long amy = users.findByUsername("cfc-amy").orElseThrow().getId();
		jdbc.update("UPDATE app_user SET onboarding_step = 'DONE' WHERE id = ?", amy);

		mvc.perform(get("/").with(user(details("cfc-amy"))))
			.andExpect(status().isOk())
			.andExpect(content().string(not(containsString("未來 12 個月最緊"))));
	}

	/** 每個月都夠：頁面寫「每個月都夠」，總覽不放最緊月份小卡（使用者 2026-12-17）。 */
	@Test
	void allMonthsEnoughNotFlagged() throws Exception {
		Long amy = users.findByUsername("cfc-amy").orElseThrow().getId();
		jdbc.update("UPDATE app_user SET onboarding_step = 'DONE' WHERE id = ?", amy);
		login("cfc-amy");
		Long bank = accounts.create(new CashAccountForm("土銀帳戶", CashAccountType.BANK_DEMAND, "土地銀行")).getId();
		recurring.create(new RecurringItemForm("薪水", RecurringDirection.INCOME, AmountMode.FIXED,
				new BigDecimal("62000"), RecurringCycle.MONTHLY, null, 28, bank, YearMonth.from(today), null));
		SecurityContextHolder.clearContext();

		mvc.perform(get("/cashflow").with(user(details("cfc-amy"))))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("每個月都夠")))
			.andExpect(content().string(not(containsString("不夠<"))));
		mvc.perform(get("/").with(user(details("cfc-amy"))))
			.andExpect(status().isOk())
			.andExpect(content().string(not(containsString("未來 12 個月最緊"))));
	}

	private void pledge(String username, String name) {
		login(username);
		Long bank = accounts.create(new CashAccountForm("土銀帳戶", CashAccountType.BANK_DEMAND, "土地銀行")).getId();
		loans.create(new LoanForm(name, LoanType.PLEDGE, "玉山銀行", LoanOrigin.EXISTING, new BigDecimal("100000"),
				today, new BigDecimal("100000"), new BigDecimal("4"), null, bank, null, null, null,
				today.plusMonths(3), RepaymentMethod.BULLET, null, null, List.of(), null, null));
		SecurityContextHolder.clearContext();
	}

	private UserDetails details(String username) {
		return userDetailsService.loadUserByUsername(username);
	}

	private void login(String username) {
		UserDetails d = details(username);
		SecurityContextHolder.getContext()
			.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(d, null, d.getAuthorities()));
	}

	private void createIfMissing(String username) {
		if (!users.existsByUsername(username)) {
			users.save(AppUser.create(username, encoder.encode("password123"), username, Role.USER,
					LocalDateTime.now(clock)));
		}
	}

}
