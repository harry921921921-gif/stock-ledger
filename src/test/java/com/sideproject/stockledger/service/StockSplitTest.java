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

import com.sideproject.stockledger.FakeTwseConfig;
import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.calculator.Position;
import com.sideproject.stockledger.dto.CashAccountForm;
import com.sideproject.stockledger.dto.CorporateActionResult;
import com.sideproject.stockledger.dto.LoanForm;
import com.sideproject.stockledger.dto.NewPledgeLine;
import com.sideproject.stockledger.dto.SplitForm;
import com.sideproject.stockledger.dto.TradeForm;
import com.sideproject.stockledger.dto.VoidResult;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.CashAccountType;
import com.sideproject.stockledger.entity.Loan;
import com.sideproject.stockledger.entity.LoanOrigin;
import com.sideproject.stockledger.entity.LoanType;
import com.sideproject.stockledger.entity.RepaymentMethod;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.entity.Trade;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;

/**
 * 股票分割（DR-058）：使用者的 00662 在 2026-11-17 一股拆成五股。記一筆「分割」：持股 × 比例、總成本不變（平均成本 ÷ 比例），
 * 這檔的質押擔保股數一起 × 比例；不扣錢、不算配股。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ TestcontainersConfig.class, FakeTwseConfig.class })
class StockSplitTest {

	private static final LocalDate PLEDGE_DAY = LocalDate.of(2026, 7, 28);

	private static final LocalDate SPLIT_DAY = LocalDate.of(2026, 8, 17);

	@Autowired
	private StockSplitService splits;

	@Autowired
	private LoanService loans;

	@Autowired
	private TradeService trades;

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

	private Long settlement;

	private Long stock00662;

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
		jdbc.update("DELETE FROM stock_price");
		jdbc.update("DELETE FROM dividend");
		jdbc.update("DELETE FROM stock");
		if (!users.existsByUsername("sp-amy")) {
			users.save(AppUser.create("sp-amy", encoder.encode("password123"), "sp-amy", Role.USER,
					LocalDateTime.now(clock)));
		}
		UserDetails details = userDetailsService.loadUserByUsername("sp-amy");
		SecurityContextHolder.getContext()
			.setAuthentication(new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities()));
		settlement = accounts.create(new CashAccountForm("元大交割戶", CashAccountType.SETTLEMENT, "元大證券")).getId();
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES "
				+ "('00646', '元大S&P500', 'ETF', 1, NOW()), ('00662', '富邦NASDAQ', 'ETF', 1, NOW())");
		stock00662 = jdbc.queryForObject("SELECT id FROM stock WHERE code = '00662'", Long.class);
	}

	@AfterEach
	void logout() {
		SecurityContextHolder.clearContext();
	}

	/** 質押了 1,000 股 00662 → 1 拆 5：持股 5,000、總成本不變、擔保 5,000；記成一筆不扣錢的「分割」交易（+4,000 股）。 */
	@Test
	void splitMultipliesHoldingAndCollateral() {
		Loan loan = loans.create(pledgeForm(List.of(line("00646", 3000L, "75.15"), line("00662", 1000L, "115.70"))));

		Trade split = splits.record(new SplitForm(SPLIT_DAY, "00662", 5, false)).trade();

		assertThat(split.getType()).isEqualTo(TradeType.SPLIT);
		assertThat(split.getShares()).isEqualTo(4000L);
		assertThat(split.getAmount()).isEqualByComparingTo("0");
		assertThat(split.getAccountId()).isNull();
		Position p = trades.portfolio().positions().get(stock00662);
		assertThat(p.shares()).isEqualTo(5000L);
		assertThat(p.cost()).isEqualByComparingTo("115700");
		assertThat(loans.collateralOf(loan.getId())).containsEntry(stock00662, 5000L);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_movement WHERE trade_id = ?", Integer.class,
				split.getId())).isZero();
	}

	/** 分割日以後才買的不算：只乘分割日（含）以前的持股。 */
	@Test
	void onlyHoldingsUpToSplitDayAreMultiplied() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));
		trades.create(opening("00662", SPLIT_DAY.plusDays(1), 2000L, "23.50"));

		Trade split = splits.record(new SplitForm(SPLIT_DAY, "00662", 5, false)).trade();

		assertThat(split.getShares()).isEqualTo(4000L);
		assertThat(trades.portfolio().positions().get(stock00662).shares()).isEqualTo(7000L);
	}

	/** 檢查：比例要是 2～100 的整數；那天沒有持股不能記；日期不能晚於今天；代號要存在。 */
	@Test
	void validation() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));

		assertThatThrownBy(() -> splits.record(new SplitForm(SPLIT_DAY, "00662", 1, false)))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("一股變成幾股要填 2～100 的整數（例如一股拆成五股填 5）");
		assertThatThrownBy(() -> splits.record(new SplitForm(SPLIT_DAY, "00662", null, false)))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("一股變成幾股要填 2～100 的整數（例如一股拆成五股填 5）");
		assertThatThrownBy(() -> splits.record(new SplitForm(PLEDGE_DAY.minusDays(1), "00662", 5, false)))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("00662 在 " + PLEDGE_DAY.minusDays(1) + " 沒有持股，不用記分割");
		assertThatThrownBy(() -> splits.record(new SplitForm(LocalDate.now(clock).plusDays(1), "00662", 5, false)))
			.isInstanceOf(TradeValidationException.class);
		assertThatThrownBy(() -> splits.record(new SplitForm(SPLIT_DAY, "9999", 5, false)))
			.isInstanceOf(TradeValidationException.class);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade WHERE type = 'SPLIT'", Integer.class)).isZero();
	}

	/** 分割交易不能用一般的修改改；作廢前要先把擔保改回來（作廢後擔保會超過持股，照原規則擋下）。 */
	@Test
	void splitCannotBeEditedAndVoidChecksCollateral() {
		loans.create(pledgeForm(List.of(line("00662", 1000L, "115.70"))));
		Trade split = splits.record(new SplitForm(SPLIT_DAY, "00662", 5, false)).trade();

		assertThatThrownBy(() -> trades.edit(split.getId(), new TradeForm(TradeType.SPLIT, SPLIT_DAY, "00662", null,
				3000L, null, null, null, null, List.of()), null))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("分割不能修改；記錯了請作廢後重新記一筆");
		assertThatThrownBy(() -> trades.voidTrade(split.getId(), null))
			.isInstanceOf(TradeValidationException.class)
			.hasMessageContaining("質押擔保");
	}

	/**
	 * 分割存的是增加的股數（DR-058）：分割日以前再新增、修改、作廢交易，分割不會重算，所以擋下來（DR-088）。
	 * 分割日當天以後的交易不受影響；作廢分割本身可以。
	 */
	@Test
	void tradesBeforeRecordedSplitAreBlocked() {
		Trade first = trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));
		Trade split = splits.record(new SplitForm(SPLIT_DAY, "00662", 5, false)).trade();

		assertThatThrownBy(() -> trades.create(opening("00662", PLEDGE_DAY.plusDays(1), 1000L, "110")))
			.isInstanceOf(TradeValidationException.class)
			.hasMessageContaining("2026-08-17 有分割");
		assertThatThrownBy(() -> trades.voidTrade(first.getId(), "記錯"))
			.isInstanceOf(TradeValidationException.class)
			.hasMessageContaining("先到股票頁作廢那筆分割");
		assertThatThrownBy(() -> trades.edit(first.getId(), opening("00662", PLEDGE_DAY, 2000L, "115.70"), "改股數"))
			.isInstanceOf(TradeValidationException.class);

		trades.create(opening("00662", SPLIT_DAY.plusDays(1), 1000L, "23"));
		trades.voidTrade(split.getId(), "重記");
		trades.create(opening("00662", PLEDGE_DAY.plusDays(1), 1000L, "110"));
	}

	/** 反分割（DR-105）：7,000 股 7 股併一股 → 1,000 股、總成本不變；擔保 3,500 → 500；記一筆減少 6,000 股的「反分割」。 */
	@Test
	void reverseSplit_reducesSharesAndCollateral() {
		Loan loan = loans.create(pledgeForm(List.of(line("00662", 7000L, "16.40"))));
		jdbc.update("UPDATE pledge_collateral SET shares = 3500");

		CorporateActionResult r = splits.record(new SplitForm(SPLIT_DAY, "00662", 7, true));

		assertThat(r.trade().getType()).isEqualTo(TradeType.REVERSE_SPLIT);
		assertThat(r.trade().getShares()).isEqualTo(6000L);
		assertThat(r.sharesBefore()).isEqualTo(7000L);
		assertThat(r.sharesAfter()).isEqualTo(1000L);
		assertThat(r.refund()).isEqualByComparingTo("0");
		assertThat(r.accountName()).isNull();
		Position p = trades.portfolio().positions().get(stock00662);
		assertThat(p.shares()).isEqualTo(1000L);
		assertThat(p.cost()).isEqualByComparingTo("114800");
		assertThat(loans.collateralOf(loan.getId())).containsEntry(stock00662, 500L);
		assertThat(r.collateralBefore()).isEqualTo(3500L);
		assertThat(r.collateralAfter()).isEqualTo(500L);
	}

	/**
	 * 作廢反分割：擔保股數照「事件前持股 ÷ 事件後持股」乘回去（捨去，不會超過持股），結果帶前後股數給畫面
	 * （code review 2026-12-19 I-2，使用者決定照比例自動還原）。
	 */
	@Test
	void reverseSplit_voidRestoresCollateral() {
		Loan loan = loans.create(pledgeForm(List.of(line("00662", 7000L, "16.40"))));
		jdbc.update("UPDATE pledge_collateral SET shares = 3500");
		CorporateActionResult r = splits.record(new SplitForm(SPLIT_DAY, "00662", 7, true));

		VoidResult v = trades.voidTrade(r.trade().getId(), "日期記錯");

		assertThat(loans.collateralOf(loan.getId())).containsEntry(stock00662, 3500L);
		assertThat(v.collateralBefore()).isEqualTo(500L);
		assertThat(v.collateralAfter()).isEqualTo(3500L);
		assertThat(trades.portfolio().positions().get(stock00662).shares()).isEqualTo(7000L);
	}

	/** 作廢一般交易、沒有質押的公司事件：擔保不動，前後都是 0。 */
	@Test
	void voidWithoutCollateral_reportsNoChange() {
		trades.create(opening("00662", PLEDGE_DAY, 7000L, "16.40"));
		CorporateActionResult r = splits.record(new SplitForm(SPLIT_DAY, "00662", 7, true));

		VoidResult v = trades.voidTrade(r.trade().getId(), null);

		assertThat(r.collateralBefore()).isZero();
		assertThat(v.collateralBefore()).isZero();
		assertThat(v.collateralAfter()).isZero();
	}

	/** 擔保併完不到 1 股：擋下並說明，不會變成資料庫錯誤（code review 2026-12-19 M-1）。 */
	@Test
	void reverseSplit_collateralBelowOneShare() {
		loans.create(pledgeForm(List.of(line("00662", 7000L, "16.40"))));
		jdbc.update("UPDATE pledge_collateral SET shares = 5");

		assertThatThrownBy(() -> splits.record(new SplitForm(SPLIT_DAY, "00662", 7, true)))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("擔保 5 股 ÷ 7 以後不到 1 股；請先到資金來源頁調整擔保股數再記反分割");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade WHERE type = 'REVERSE_SPLIT'", Integer.class))
			.isZero();
	}

	/** 併完至少要剩 1 股。 */
	@Test
	void reverseSplit_needsAtLeastOneShareLeft() {
		trades.create(opening("00662", PLEDGE_DAY, 5L, "115.70"));

		assertThatThrownBy(() -> splits.record(new SplitForm(SPLIT_DAY, "00662", 7, true)))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("00662 在 " + SPLIT_DAY + " 持股 5 股，7 股併一股後不到 1 股");
	}

	/** 幾股併一股要是 2～100 的整數。 */
	@Test
	void reverseSplit_ratioOutOfRange() {
		trades.create(opening("00662", PLEDGE_DAY, 7000L, "16.40"));

		for (Integer n : new Integer[] { 1, 101, null }) {
			assertThatThrownBy(() -> splits.record(new SplitForm(SPLIT_DAY, "00662", n, true)))
				.isInstanceOf(TradeValidationException.class)
				.hasMessage("幾股併成一股要填 2～100 的整數（例如七股併一股填 7）");
		}
	}

	/** 一般的新增交易也不能記反分割、減資（DR-105）。 */
	@Test
	void create_rejectsCorporateActionTypes() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));

		assertThatThrownBy(() -> trades.create(new TradeForm(TradeType.REVERSE_SPLIT, SPLIT_DAY, "00662", null, 500L,
				null, null, null, null, List.of())))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("反分割請用「分割／反分割」記錄");
		assertThatThrownBy(() -> trades.create(new TradeForm(TradeType.CAPITAL_REDUCTION, SPLIT_DAY, "00662", null,
				300L, BigDecimal.ZERO, null, null, BigDecimal.ZERO, List.of())))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("減資請用「減資」記錄");
	}

	/** 減資和分割一樣不能修改；減資以前的交易先擋下；持股扣掉反分割與減資減少的股數（DR-088、DR-105）。 */
	@Test
	void reductionRulesMatchSplit() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));
		Trade reduction = trades.createCorporateAction(new TradeForm(TradeType.CAPITAL_REDUCTION, SPLIT_DAY, "00662",
				settlement, 300L, new BigDecimal("3"), null, null, new BigDecimal("3000"), List.of()));
		trades.createCorporateAction(new TradeForm(TradeType.REVERSE_SPLIT, SPLIT_DAY.plusDays(1), "00662", null, 350L,
				null, null, null, null, List.of()));

		assertThat(trades.heldOn("00662", SPLIT_DAY.plusDays(1)).shares()).isEqualTo(350L);
		assertThatThrownBy(() -> trades.edit(reduction.getId(), new TradeForm(TradeType.CAPITAL_REDUCTION, SPLIT_DAY,
				"00662", settlement, 200L, new BigDecimal("3"), null, null, new BigDecimal("3000"), List.of()), null))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("減資不能修改；記錯了請作廢後重新記一筆");
		assertThatThrownBy(() -> trades.create(opening("00662", PLEDGE_DAY.plusDays(1), 1000L, "110")))
			.isInstanceOf(TradeValidationException.class)
			.hasMessageContaining(SPLIT_DAY + " 有減資");
	}

	/** 減資退款記一筆「減資退款」現金異動進交割戶；作廢減資時一起作廢；沒有退款就沒有現金異動、也不留帳戶。 */
	@Test
	void reductionRefundMovement() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));
		Trade refund = trades.createCorporateAction(new TradeForm(TradeType.CAPITAL_REDUCTION, SPLIT_DAY, "00662",
				settlement, 300L, new BigDecimal("3"), null, null, new BigDecimal("3000"), List.of()));

		assertThat(jdbc.queryForObject("SELECT type FROM cash_movement WHERE trade_id = ?", String.class, refund.getId()))
			.isEqualTo("STOCK_REDUCTION");
		assertThat(jdbc.queryForObject("SELECT amount FROM cash_movement WHERE trade_id = ?", BigDecimal.class,
				refund.getId())).isEqualByComparingTo("3000");
		trades.voidTrade(refund.getId(), null);
		assertThat(jdbc.queryForObject("SELECT voided FROM cash_movement WHERE trade_id = ?", Boolean.class,
				refund.getId())).isTrue();

		Trade noRefund = trades.createCorporateAction(new TradeForm(TradeType.CAPITAL_REDUCTION, SPLIT_DAY, "00662",
				settlement, 500L, BigDecimal.ZERO, null, null, BigDecimal.ZERO, List.of()));
		assertThat(noRefund.getAccountId()).isNull();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_movement WHERE trade_id = ?", Integer.class,
				noRefund.getId())).isZero();
	}

	/**
	 * 公司事件本身也受 DR-088 限制（code review 2026-12-19 I-4a）：後面已經有反分割時，前面補記或作廢減資，
	 * 反分割存的股數就不對了，所以擋下；作廢最後一筆公司事件可以。
	 */
	@Test
	void corporateActionsBeforeLaterOneAreBlocked() {
		trades.create(opening("00662", PLEDGE_DAY, 7000L, "16.40"));
		Trade reduction = trades.createCorporateAction(new TradeForm(TradeType.CAPITAL_REDUCTION, SPLIT_DAY, "00662",
				null, 2100L, BigDecimal.ZERO, null, null, BigDecimal.ZERO, List.of()));
		Trade reverse = splits.record(new SplitForm(SPLIT_DAY.plusDays(5), "00662", 7, true)).trade();

		assertThatThrownBy(() -> trades.voidTrade(reduction.getId(), "記錯"))
			.isInstanceOf(TradeValidationException.class)
			.hasMessageContaining(SPLIT_DAY.plusDays(5) + " 有反分割");
		assertThatThrownBy(() -> trades.createCorporateAction(new TradeForm(TradeType.CAPITAL_REDUCTION,
				SPLIT_DAY.plusDays(1), "00662", null, 100L, BigDecimal.ZERO, null, null, BigDecimal.ZERO, List.of())))
			.isInstanceOf(TradeValidationException.class)
			.hasMessageContaining(SPLIT_DAY.plusDays(5) + " 有反分割");

		trades.voidTrade(reverse.getId(), "重記");
		trades.voidTrade(reduction.getId(), "重記");
	}

	/**
	 * 同一天、比事件先記的交易算在事件裡（同一天依 id 排序），作廢或修改它事件的股數就不對了，所以也擋下
	 * （code review 2026-12-19 I-4b）；事件之後才記的同一天交易不算在事件裡，可以作廢。
	 */
	@Test
	void sameDayTradeRecordedBeforeEventIsBlocked() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));
		Trade sameDay = trades.create(opening("00662", SPLIT_DAY, 1000L, "110"));
		trades.createCorporateAction(new TradeForm(TradeType.CAPITAL_REDUCTION, SPLIT_DAY, "00662", null, 1000L,
				BigDecimal.ZERO, null, null, BigDecimal.ZERO, List.of()));

		assertThatThrownBy(() -> trades.voidTrade(sameDay.getId(), "記錯"))
			.isInstanceOf(TradeValidationException.class)
			.hasMessageContaining(SPLIT_DAY + " 有減資");
		assertThatThrownBy(() -> trades.edit(sameDay.getId(), opening("00662", SPLIT_DAY, 500L, "110"), "改股數"))
			.isInstanceOf(TradeValidationException.class)
			.hasMessageContaining(SPLIT_DAY + " 有減資");

		Trade after = trades.create(opening("00662", SPLIT_DAY, 300L, "40"));
		trades.voidTrade(after.getId(), "記錯");
	}

	/** 一般的新增交易不能記分割（要走分割表單，擔保才會一起改）。 */
	@Test
	void genericCreateRejectsSplit() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));

		assertThatThrownBy(() -> trades.create(new TradeForm(TradeType.SPLIT, SPLIT_DAY, "00662", null, 4000L, null,
				null, null, null, List.of())))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("股票分割請用「股票分割」記錄");
	}

	private static TradeForm opening(String code, LocalDate date, long shares, String price) {
		return new TradeForm(TradeType.OPENING, date, code, null, shares, new BigDecimal(price), null, null, null,
				List.of());
	}

	private static NewPledgeLine line(String code, Long shares, String price) {
		return new NewPledgeLine(code, shares, PLEDGE_DAY, new BigDecimal(price), null);
	}

	private LoanForm pledgeForm(List<NewPledgeLine> rows) {
		return new LoanForm("元大質押0728", LoanType.PLEDGE, "元大證券", LoanOrigin.NEW, null, PLEDGE_DAY,
				new BigDecimal("200000"), new BigDecimal("4.25"), null, settlement, null, null, null,
				PLEDGE_DAY.plusMonths(6), RepaymentMethod.BULLET, null, null, List.of(), null, null, rows);
	}

}
