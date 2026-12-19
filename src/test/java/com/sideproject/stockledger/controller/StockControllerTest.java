package com.sideproject.stockledger.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.test.context.support.TestExecutionEvent;
import org.springframework.security.test.context.support.WithUserDetails;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.dto.LoanForm;
import com.sideproject.stockledger.dto.PrincipalForm;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.LoanOrigin;
import com.sideproject.stockledger.entity.LoanType;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;
import com.sideproject.stockledger.service.LoanService;

/** 股票頁（spec 第 3 節第 3 頁、設計文件 2026-10-23-stocks 8）。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class StockControllerTest {

	private static final Pattern TOKEN = Pattern.compile("name=\"formToken\" value=\"([^\"]+)\"");

	@Autowired
	private MockMvc mvc;

	@Autowired
	private LoanService loans;

	@Autowired
	private AppUserDetailsService userDetailsService;

	@Autowired
	private AppUserRepository users;

	@Autowired
	private PasswordEncoder encoder;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private Clock clock;

	private LocalDate today;
	private Long amyId;
	private Long benId;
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
		amyId = createIfMissing("sc-amy");
		benId = createIfMissing("sc-ben");
		if (!users.existsByUsername("sc-admin")) {
			users.save(AppUser.create("sc-admin", encoder.encode("password123"), "sc-admin", Role.ADMIN,
					LocalDateTime.now(clock)));
		}
		today = LocalDate.now(clock);
		jdbc.update("INSERT INTO cash_account (user_id, name, type, institution, created_at) "
				+ "VALUES (?, '玉山交割戶', 'SETTLEMENT', '玉山證券', NOW())", amyId);
		settlement = jdbc.queryForObject("SELECT id FROM cash_account WHERE user_id = ?", Long.class, amyId);
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('0056', '元大高股息', "
				+ "'ETF', 4, NOW())");
	}

	/** 側欄的股票可以點；沒有交易時有說明。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void emptyPage() throws Exception {
		mvc.perform(get("/stocks"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("<a class=\"nav-item active\" href=\"/stocks\">股票</a>")))
			.andExpect(content().string(containsString("還沒有持股")))
			.andExpect(content().string(containsString("還沒有股價")));
	}

	/** 用表單買進並選資金來源：自動記交割戶扣款，股票頁列出持股與資金來源比例。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void buyViaFormWithAllocation() throws Exception {
		Long pledge = loans.create(new LoanForm("玉山質押", LoanType.PLEDGE, "玉山銀行", LoanOrigin.EXISTING,
				new BigDecimal("400000"), today.minusDays(1), new BigDecimal("400000"), new BigDecimal("3"), null,
				settlement, 25, null, null, null)).getId();
		MockHttpSession session = new MockHttpSession();
		String form = mvc.perform(get("/stocks/trades/new").session(session)).andReturn().getResponse()
			.getContentAsString();
		assertThat(form).contains("name=\"allocations[0].amount\"").contains("玉山質押");

		mvc.perform(post("/stocks/trades/new").session(session).with(csrf()).param("formToken", token(form))
				.param("type", "BUY").param("date", today.toString()).param("stockCode", "0056")
				.param("shares", "1000").param("price", "58.75").param("accountId", settlement.toString())
				.param("allocations[0].loanId", pledge.toString()).param("allocations[0].amount", "50000"))
			.andExpect(redirectedUrl("/stocks"))
			.andExpect(flash().attribute("message", "已新增買進：0056"));

		assertThat(jdbc.queryForObject("SELECT amount FROM source_allocation", BigDecimal.class))
			.isEqualByComparingTo("50000");
		mvc.perform(get("/stocks"))
			.andExpect(content().string(containsString("0056 元大高股息")))
			.andExpect(content().string(containsString("58,833")))
			.andExpect(content().string(containsString("自有 15%、玉山質押 85%")));
		mvc.perform(get("/funding"))
			.andExpect(content().string(containsString("買進紀錄")))
			.andExpect(content().string(containsString(">58.75<")))
			.andExpect(content().string(containsString(">50,000<")));
	}

	/** 輸入錯誤留在表單並顯示原因；一次性代號還給使用者，修正後可以再送。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void errorsStayOnForm() throws Exception {
		MockHttpSession session = new MockHttpSession();
		String token = token(mvc.perform(get("/stocks/trades/new").session(session)).andReturn().getResponse()
			.getContentAsString());

		mvc.perform(post("/stocks/trades/new").session(session).with(csrf()).param("formToken", token)
				.param("type", "BUY").param("date", today.toString()).param("stockCode", "9999")
				.param("shares", "1000").param("price", "10").param("accountId", settlement.toString()))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("找不到這個上市或上櫃股票代號：9999")));
		mvc.perform(post("/stocks/trades/new").session(session).with(csrf()).param("formToken", token)
				.param("type", "BUY").param("date", today.toString()).param("stockCode", "0056")
				.param("shares", "1000").param("price", "10").param("accountId", settlement.toString()))
			.andExpect(redirectedUrl("/stocks"));
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade", Integer.class)).isEqualTo(1);
	}

	/** 手續費打錯格式：顯示整數金額的訊息，不會出現借款的「開辦費」字樣（messages.properties 的 form.fee 兩頁共用）。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void badFeeSaysNothingAboutLoanFee() throws Exception {
		MockHttpSession session = new MockHttpSession();
		String token = token(mvc.perform(get("/stocks/trades/new").session(session)).andReturn().getResponse()
			.getContentAsString());

		mvc.perform(post("/stocks/trades/new").session(session).with(csrf()).param("formToken", token)
				.param("type", "BUY").param("date", today.toString()).param("stockCode", "0056")
				.param("shares", "1000").param("price", "10").param("fee", "abc")
				.param("accountId", settlement.toString()))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("請輸入整數金額")))
			.andExpect(content().string(not(containsString("開辦費"))));
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade", Integer.class)).isZero();
	}

	/** 修改（寫修改紀錄）、作廢；全部異動頁點交易自動記的那筆，會轉到交易的修改頁。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void editAndVoid() throws Exception {
		Long trade = buy();
		Long movement = jdbc.queryForObject("SELECT id FROM cash_movement WHERE trade_id = ?", Long.class, trade);
		mvc.perform(get("/assets/movements/{id}/edit", movement))
			.andExpect(redirectedUrl("/stocks/trades/" + trade + "/edit"));
		mvc.perform(get("/stocks/trades/{id}/edit", trade))
			.andExpect(content().string(containsString("修改交易")))
			.andExpect(content().string(containsString("value=\"58.75\"")));

		mvc.perform(post("/stocks/trades/{id}/edit", trade).with(csrf()).param("type", "BUY")
				.param("date", today.toString()).param("stockCode", "0056").param("shares", "1000")
				.param("price", "58.70").param("accountId", settlement.toString()).param("reason", "價格打錯"))
			.andExpect(redirectedUrl("/stocks"));
		assertThat(jdbc.queryForObject("SELECT amount FROM trade WHERE id = ?", BigDecimal.class, trade))
			.isEqualByComparingTo("58783");
		mvc.perform(get("/stocks")).andExpect(content().string(containsString("已修改")));

		mvc.perform(post("/stocks/trades/{id}/void", trade).with(csrf()).param("reason", "記錯"))
			.andExpect(flash().attribute("message", "已作廢這筆交易（自動記的現金異動也一起作廢）"));
		mvc.perform(get("/stocks")).andExpect(content().string(containsString("已作廢")));
	}

	/** 配息入帳：從提醒點進來會帶入金額；存好後算進累計配息。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void recordDividendViaForm() throws Exception {
		buy();
		MockHttpSession session = new MockHttpSession();
		String form = mvc.perform(get("/stocks/dividends/new").session(session).param("code", "0056")
				.param("amount", "1720").param("nhi", "0")).andReturn().getResponse().getContentAsString();
		assertThat(form).contains("value=\"1720\"").contains("value=\"0056\"");

		mvc.perform(post("/stocks/dividends/new").session(session).with(csrf()).param("formToken", token(form))
				.param("stockCode", "0056").param("date", today.toString())
				.param("accountId", settlement.toString()).param("amount", "1720").param("nhi", "0"))
			.andExpect(redirectedUrl("/stocks"));

		mvc.perform(get("/stocks")).andExpect(content().string(containsString(">1,720<")));
	}

	/** 最近的配息就地改成實際金額（DR-092）：表格、狀態標籤、存好後標「實際 · 照存摺」、可以改回。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void dividendActualAmountInPlace() throws Exception {
		buy();
		MockHttpSession session = new MockHttpSession();
		String form = mvc.perform(get("/stocks/dividends/new").session(session).param("code", "0056")
				.param("amount", "1720").param("nhi", "0")).andReturn().getResponse().getContentAsString();
		mvc.perform(post("/stocks/dividends/new").session(session).with(csrf()).param("formToken", token(form))
				.param("stockCode", "0056").param("date", today.toString())
				.param("accountId", settlement.toString()).param("amount", "1720").param("nhi", "0"));
		Long id = jdbc.queryForObject("SELECT id FROM cash_movement WHERE type = 'DIVIDEND'", Long.class);

		mvc.perform(get("/stocks"))
			.andExpect(content().string(containsString("最近的配息")))
			.andExpect(content().string(containsString("存成實際金額")));

		mvc.perform(post("/stocks/dividends/" + id + "/actual").with(csrf()).param("amount", "1,721")
				.param("basis", "PASSBOOK"))
			.andExpect(redirectedUrl("/stocks#dividend-" + id));
		mvc.perform(get("/stocks"))
			.andExpect(content().string(containsString("實際 · 照存摺")))
			.andExpect(content().string(containsString(">1,721<")));

		mvc.perform(post("/stocks/dividends/" + id + "/actual").with(csrf()).param("amount", "abc")
				.param("basis", "PASSBOOK"))
			.andExpect(flash().attribute("message", "實際入帳金額要是正整數"));
	}

	/** 交易的手續費就地改成實際金額（DR-092 第 2 階段）：展開按鈕與表單列、存好後標「實際 · 照券商對帳單」、可以改回。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void tradeFeeActualAmountInPlace() throws Exception {
		buy();
		Long id = jdbc.queryForObject("SELECT MAX(id) FROM trade WHERE type = 'BUY'", Long.class);
		long fee = jdbc.queryForObject("SELECT fee FROM trade WHERE id = ?", Long.class, id);

		mvc.perform(get("/stocks"))
			.andExpect(content().string(containsString("aria-controls=\"trade-edit-" + id + "\"")))
			.andExpect(content().string(containsString("id=\"trade-edit-" + id + "\" hidden")))
			.andExpect(content().string(containsString("系統算 " + fee)));

		mvc.perform(post("/stocks/trades/" + id + "/actual").with(csrf()).param("fee", String.valueOf(fee - 1))
				.param("basis", "STATEMENT"))
			.andExpect(redirectedUrl("/stocks#trade-" + id));
		mvc.perform(get("/stocks"))
			.andExpect(content().string(containsString("實際 · 照券商對帳單")))
			.andExpect(content().string(containsString("差 −1")))
			.andExpect(content().string(containsString("改回系統算的")));

		mvc.perform(post("/stocks/trades/" + id + "/revert").with(csrf()))
			.andExpect(redirectedUrl("/stocks#trade-" + id));
		assertThat(jdbc.queryForObject("SELECT fee FROM trade WHERE id = ?", Long.class, id)).isEqualTo(fee);
	}

	/** 交易紀錄表格合併欄位（使用者 2026-12-18 選 A）：手續費＋證交稅併成「費用」、帳戶放股票下面，10 欄變 7 欄，展開列跟著跨 7 欄。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void tradeTableCompactColumns() throws Exception {
		buy();
		Long id = jdbc.queryForObject("SELECT MAX(id) FROM trade WHERE type = 'BUY'", Long.class);

		mvc.perform(get("/stocks"))
			.andExpect(content().string(containsString("<th class=\"num\">費用</th>")))
			.andExpect(content().string(not(containsString("<th class=\"num\">證交稅</th>"))))
			.andExpect(content().string(not(containsString("<th>帳戶</th>"))))
			.andExpect(content().string(containsString("id=\"trade-edit-" + id + "\" hidden")))
			.andExpect(content().string(containsString("<td colspan=\"7\">")))
			.andExpect(content().string(not(containsString("<td colspan=\"10\">"))));
	}

	/** 年化報酬率（DR-100）：今天才買顯示「未滿一年」；改成兩年前的期初持股就有數字，滑鼠停留提示期初起算日。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void annualizedReturnShown() throws Exception {
		Long id = buy();
		Long stockId = jdbc.queryForObject("SELECT id FROM stock WHERE code = '0056'", Long.class);
		jdbc.update("INSERT INTO stock_price (stock_id, trade_date, close_price) VALUES (?, ?, 60)", stockId, today);

		mvc.perform(get("/stocks"))
			.andExpect(content().string(containsString("年化：未滿一年")));

		jdbc.update("UPDATE trade SET type = 'OPENING', trade_date = ?, account_id = NULL, price = NULL, fee = NULL WHERE id = ?",
				today.minusDays(730), id);
		mvc.perform(get("/stocks"))
			.andExpect(content().string(not(containsString("年化：未滿一年"))))
			.andExpect(content().string(containsString("title=\"期初持股從 " + today.minusDays(730) + " 起算\"")));
		// 總覽：引導完成後才會顯示（新帳號預設先走第一次使用引導）
		jdbc.update("UPDATE app_user SET onboarding_step = 'DONE' WHERE username = 'sc-amy'");
		mvc.perform(get("/"))
			.andExpect(content().string(containsString("title=\"期初持股從 " + today.minusDays(730) + " 起算\"")));
	}

	/** 持股表格合併欄位（使用者 2026-12-18 選 A）：成本放收盤價下面、報酬率放帳面損益下面、含息報酬率放累計配息下面，11 欄變 8 欄。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void holdingsTableCompactColumns() throws Exception {
		buy();

		mvc.perform(get("/stocks"))
			.andExpect(content().string(containsString("<th class=\"num\">收盤價</th><th class=\"num\">市值</th><th class=\"num\">帳面損益</th><th class=\"num\">累計配息</th>")))
			.andExpect(content().string(not(containsString("<th class=\"num\">平均成本</th>"))))
			.andExpect(content().string(not(containsString("<th class=\"num\">含息報酬率</th>"))))
			.andExpect(content().string(containsString("成本 ")))
			.andExpect(content().string(containsString("含息 ")))
			.andExpect(content().string(not(containsString("<td colspan=\"11\">"))));
	}

	/** 持股股數對帳（DR-092 第 4 階段）：一樣、少記（列出漏記的配股）、打錯字；不寫任何東西。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void sharesCheck() throws Exception {
		buy();
		jdbc.update("UPDATE trade SET trade_date = ?", today.minusDays(30));
		Long stockId = jdbc.queryForObject("SELECT id FROM stock WHERE code = '0056'", Long.class);
		jdbc.update("INSERT INTO dividend (stock_id, ex_date, cash_per_share, stock_ratio, updated_at) VALUES (?, ?, 1, 0.05, NOW())",
				stockId, today.minusDays(10));
		int trades = jdbc.queryForObject("SELECT COUNT(*) FROM trade", Integer.class);

		mvc.perform(get("/stocks"))
			.andExpect(content().string(containsString("id=\"shares-check-" + stockId + "\" hidden")));
		mvc.perform(get("/stocks").param("check", "0056").param("brokerShares", "1,000"))
			.andExpect(content().string(containsString("帳上和券商都是 1,000 股")));
		mvc.perform(get("/stocks").param("check", "0056").param("brokerShares", "1050"))
			.andExpect(content().string(not(containsString("id=\"shares-check-" + stockId + "\" hidden"))))
			.andExpect(content().string(containsString("帳上少記 50 股")))
			.andExpect(content().string(containsString(today.minusDays(10) + " 除權有配股（每股 0.05）")))
			.andExpect(content().string(containsString("type=STOCK_DIVIDEND&amp;code=0056")));
		mvc.perform(get("/stocks").param("check", "0056").param("brokerShares", "abc"))
			.andExpect(content().string(containsString("請填券商庫存股數")));

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade", Integer.class)).isEqualTo(trades);
	}

	/** 預估年配息改成展開式（DR-093）：格子只有數字和 ▸，展開列（預設收起）有下次配息、次數來源、最近除息。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void dividendOutlookRow() throws Exception {
		buy();
		Long stockId = jdbc.queryForObject("SELECT id FROM stock WHERE code = '0056'", Long.class);
		jdbc.update("INSERT INTO dividend (stock_id, ex_date, cash_per_share, pay_date, updated_at) VALUES (?, ?, 1.72, ?, NOW())",
				stockId, today.plusDays(5), today.plusDays(25));
		mvc.perform(get("/stocks"))
			.andExpect(content().string(containsString("aria-controls=\"dividend-outlook-" + stockId + "\"")))
			.andExpect(content().string(containsString("id=\"dividend-outlook-" + stockId + "\" hidden")))
			.andExpect(content().string(containsString("下次配息")))
			.andExpect(content().string(containsString(today.plusDays(25) + " · 約 ")))
			// 共用設定裡 0056 已經手動設了年配息次數
			.andExpect(content().string(containsString("手動設定")));
	}

	/** 年配息次數是共用資料：一般使用者看不到設定表單，直接送也會被擋（403）。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void dividendsPerYearIsAdminOnly() throws Exception {
		buy();
		mvc.perform(get("/stocks"))
			.andExpect(content().string(org.hamcrest.Matchers.not(containsString("dividends-per-year"))));
		mvc.perform(post("/stocks/0056/dividends-per-year").with(csrf()).param("times", "1"))
			.andExpect(status().isForbidden());
		assertThat(jdbc.queryForObject("SELECT dividends_per_year FROM stock WHERE code = '0056'", Integer.class))
			.isEqualTo(4);
	}

	/** 管理者：設定一年配息 12 次（setUp 是 4 次）。 */
	@Test
	@WithUserDetails(value = "sc-admin", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void adminSetsDividendsPerYear() throws Exception {
		mvc.perform(post("/stocks/0056/dividends-per-year").with(csrf()).param("times", "12"))
			.andExpect(redirectedUrl("/stocks"))
			.andExpect(flash().attribute("message", "已設定 0056 一年配息 12 次"));
		assertThat(jdbc.queryForObject("SELECT dividends_per_year FROM stock WHERE code = '0056'", Integer.class))
			.isEqualTo( 12);
	}

	/** 別人的交易：看不到也改不到（404）。 */
	@Test
	@WithUserDetails(value = "sc-ben", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void othersTradesAreNotFound() throws Exception {
		jdbc.update("INSERT INTO trade (user_id, type, trade_date, stock_id, account_id, shares, price, fee, amount, "
				+ "voided, created_at) SELECT ?, 'BUY', ?, id, ?, 1000, 10, 20, 10020, FALSE, NOW() FROM stock",
				amyId, today, settlement);
		Long trade = jdbc.queryForObject("SELECT id FROM trade", Long.class);

		mvc.perform(get("/stocks/trades/{id}/edit", trade)).andExpect(status().isNotFound());
		mvc.perform(post("/stocks/trades/{id}/void", trade).with(csrf())).andExpect(status().isNotFound());
		assertThat(benId).isNotEqualTo(amyId);
	}

	/** 持股質押中：名稱旁標「質押中 1,000 股」；還清後標籤消失（設計文件 2026-11-04 4.3）。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void holdingShowsPledgedShares() throws Exception {
		buy();
		mvc.perform(get("/stocks")).andExpect(content().string(not(containsString("質押中"))));
		loginAmy();
		Long pledge = loans.create(new LoanForm("玉山質押", LoanType.PLEDGE, "玉山銀行", LoanOrigin.EXISTING,
				new BigDecimal("400000"), today.minusDays(1), new BigDecimal("400000"), new BigDecimal("3"), null,
				settlement, 25, null, null, null)).getId();
		loans.setCollateral(pledge, "0056", 1000L);

		mvc.perform(get("/stocks")).andExpect(content().string(containsString("質押中 1,000 股")));

		loginAmy();
		loans.repay(pledge, new PrincipalForm(today, new BigDecimal("400000"), settlement));
		mvc.perform(get("/stocks")).andExpect(content().string(not(containsString("質押中"))));
	}

	private Long buy() throws Exception {
		MockHttpSession session = new MockHttpSession();
		String token = token(mvc.perform(get("/stocks/trades/new").session(session)).andReturn().getResponse()
			.getContentAsString());
		mvc.perform(post("/stocks/trades/new").session(session).with(csrf()).param("formToken", token)
				.param("type", "BUY").param("date", today.toString()).param("stockCode", "0056")
				.param("shares", "1000").param("price", "58.75").param("accountId", settlement.toString()))
			.andExpect(redirectedUrl("/stocks"));
		return jdbc.queryForObject("SELECT MAX(id) FROM trade", Long.class);
	}

	/** mvc.perform 之後測試執行緒的登入會被清掉；直接呼叫 Service 前重新登入。 */
	private void loginAmy() {
		UserDetails details = userDetailsService.loadUserByUsername("sc-amy");
		SecurityContextHolder.getContext().setAuthentication(
				UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
	}

	private static String token(String html) {
		Matcher m = TOKEN.matcher(html);
		assertThat(m.find()).isTrue();
		return m.group(1);
	}

	private Long createIfMissing(String username) {
		if (!users.existsByUsername(username)) {
			users.save(AppUser.create(username, encoder.encode("password123"), username, Role.USER,
					LocalDateTime.now(clock)));
		}
		return users.findByUsername(username).orElseThrow().getId();
	}


	/** 股票分割（DR-058）：股票頁有「股票分割」，分割有自己的表單；一般交易表單不列分割。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void splitHasOwnForm() throws Exception {
		mvc.perform(get("/stocks"))
			.andExpect(content().string(containsString("href=\"/stocks/split\"")));
		mvc.perform(get("/stocks/split"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("一股變成幾股")));
		mvc.perform(get("/stocks/trades/new"))
			.andExpect(content().string(org.hamcrest.Matchers.not(containsString("value=\"SPLIT\""))));
	}

	/** 用表單記反分割（DR-105）：成功訊息寫出前後股數。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void postReverseSplit_redirectsWithMessage() throws Exception {
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('00632R', "
				+ "'元大台灣50反1', 'ETF', 1, NOW())");
		jdbc.update("INSERT INTO trade (user_id, type, trade_date, stock_id, shares, amount, created_at) "
				+ "SELECT ?, 'OPENING', ?, id, 7000, 22960, NOW() FROM stock WHERE code = '00632R'", amyId,
				today.minusDays(10));
		MockHttpSession session = new MockHttpSession();
		String form = mvc.perform(get("/stocks/split").session(session)).andReturn().getResponse()
			.getContentAsString();
		assertThat(form).contains("反分割");

		mvc.perform(post("/stocks/split").session(session).with(csrf()).param("formToken", token(form))
				.param("date", today.minusDays(2).toString()).param("stockCode", "00632R").param("ratio", "7")
				.param("reverse", "true"))
			.andExpect(redirectedUrl("/stocks"))
			.andExpect(flash().attribute("message",
					"已記錄反分割：00632R 7 股併一股（7,000 股變 1,000 股，擔保股數也一起 ÷ 7）"));
	}

	/** 從減資提醒點進來（DR-105）：表單帶好代號與日期，有退款帳戶的選單。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void getReductionForm_prefillsCodeAndDate() throws Exception {
		mvc.perform(get("/stocks/reduction").param("code", "2371").param("date", "2025-06-23"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("value=\"2371\"")))
			.andExpect(content().string(containsString("value=\"2025-06-23\"")))
			.andExpect(content().string(containsString("玉山交割戶")));
	}

	/** 用表單記減資（DR-105）：成功訊息寫出前後股數、退款與帳戶。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void postReduction_redirectsWithMessage() throws Exception {
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES ('2371', '大同', "
				+ "'STOCK', 1, NOW())");
		jdbc.update("INSERT INTO trade (user_id, type, trade_date, stock_id, shares, amount, created_at) "
				+ "SELECT ?, 'OPENING', ?, id, 1000, 40150, NOW() FROM stock WHERE code = '2371'", amyId,
				today.minusDays(10));
		MockHttpSession session = new MockHttpSession();
		String form = mvc.perform(get("/stocks/reduction").session(session)).andReturn().getResponse()
			.getContentAsString();

		mvc.perform(post("/stocks/reduction").session(session).with(csrf()).param("formToken", token(form))
				.param("date", today.minusDays(2).toString()).param("stockCode", "2371").param("perThousand", "700")
				.param("refundPerShare", "3").param("accountId", settlement.toString()))
			.andExpect(redirectedUrl("/stocks"))
			.andExpect(flash().attribute("message", "已記錄 2371 減資：1,000 股變 700 股，退款 3,000 元進玉山交割戶"));
	}

	/** 減資提醒按「我已處理」（DR-105）：記下來、回總覽。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void dismissReductionAlert_redirectsHome() throws Exception {
		jdbc.update("INSERT INTO price_adjustment_event (stock_id, event_date, kind, pre_close, ref_price, source, "
				+ "fetched_at) SELECT id, ?, 'REDUCTION', 40.15, 41.73, 'TWSE_REDUCTION', NOW() FROM stock "
				+ "WHERE code = '0056'", today.minusDays(3));
		Long eventId = jdbc.queryForObject("SELECT id FROM price_adjustment_event", Long.class);
		try {
			mvc.perform(post("/stocks/reduction-alerts/dismiss").with(csrf()).param("eventId", eventId.toString()))
				.andExpect(redirectedUrl("/"));
			assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reduction_alert_dismissal WHERE user_id = ?",
					Integer.class, amyId)).isOne();
		}
		finally {
			jdbc.update("DELETE FROM reduction_alert_dismissal");
			jdbc.update("DELETE FROM price_adjustment_event");
		}
	}

	/** 從分割提醒點進來（DR-072）：表單帶好代號與日期。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void splitFormPrefilledFromNotice() throws Exception {
		mvc.perform(get("/stocks/split").param("code", "0056").param("date", "2026-11-20"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("value=\"0056\"")))
			.andExpect(content().string(containsString("value=\"2026-11-20\"")));
	}

	/** 跌幅提醒按「不是分割」（DR-072）：記下來、回總覽；代號不存在只顯示訊息。 */
	@Test
	@WithUserDetails(value = "sc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void dismissSplitAlert() throws Exception {
		jdbc.update("DELETE FROM split_alert_dismissal");
		mvc.perform(post("/stocks/split-alerts/dismiss").param("code", "0056").param("date", "2026-11-20").with(csrf()))
			.andExpect(redirectedUrl("/"));
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM split_alert_dismissal WHERE user_id = ?", Integer.class,
				amyId)).isEqualTo(1);

		mvc.perform(post("/stocks/split-alerts/dismiss").param("code", "9999").param("date", "2026-11-20").with(csrf()))
			.andExpect(redirectedUrl("/"))
			.andExpect(flash().attribute("message", "找不到這個上市或上櫃股票代號"));
		jdbc.update("DELETE FROM split_alert_dismissal");
	}

}
