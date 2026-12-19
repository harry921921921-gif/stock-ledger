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
import com.sideproject.stockledger.dto.ReductionForm;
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
 * 減資（DR-105）：每 1,000 股換發 K 股，股數無條件捨去；退還股款 ＝ 持股 × 每股退還現金（元以下捨去），進交割帳戶、總成本扣掉；
 * 彌補虧損的減資不退錢。擔保股數一樣 × K ÷ 1000 捨去。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ TestcontainersConfig.class, FakeTwseConfig.class })
class CapitalReductionServiceTest {

	private static final LocalDate PLEDGE_DAY = LocalDate.of(2026, 7, 28);

	private static final LocalDate REDUCTION_DAY = LocalDate.of(2026, 8, 17);

	@Autowired
	private CapitalReductionService reductions;

	@Autowired
	private TotalAssetsService totalAssets;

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
		if (!users.existsByUsername("cr-amy")) {
			users.save(AppUser.create("cr-amy", encoder.encode("password123"), "cr-amy", Role.USER,
					LocalDateTime.now(clock)));
		}
		UserDetails details = userDetailsService.loadUserByUsername("cr-amy");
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

	/** 持股 1,000、每仟股換發 700、每股退 3 元：減少 300 股、退款 3,000 進交割帳戶、總成本扣 3,000。 */
	@Test
	void recordReduction_cashRefund() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));
		BigDecimal before = totalAssets.systemBalance(settlement);

		CorporateActionResult r = reductions.record(form(700, "3", settlement));

		assertThat(r.trade().getType()).isEqualTo(TradeType.CAPITAL_REDUCTION);
		assertThat(r.trade().getShares()).isEqualTo(300L);
		assertThat(r.trade().getAmount()).isEqualByComparingTo("3000");
		assertThat(r.sharesBefore()).isEqualTo(1000L);
		assertThat(r.sharesAfter()).isEqualTo(700L);
		assertThat(r.refund()).isEqualByComparingTo("3000");
		assertThat(r.accountName()).isEqualTo("元大交割戶");
		assertThat(totalAssets.systemBalance(settlement)).isEqualByComparingTo(before.add(new BigDecimal("3000")));
		Position p = trades.portfolio().positions().get(stock00662);
		assertThat(p.shares()).isEqualTo(700L);
		assertThat(p.cost()).isEqualByComparingTo("112700");
	}

	/** 彌補虧損：每仟股換發 500、不退錢 → 減少 500 股、金額 0、沒有現金異動。 */
	@Test
	void recordReduction_lossCovering() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));

		CorporateActionResult r = reductions.record(form(500, "0", null));

		assertThat(r.trade().getShares()).isEqualTo(500L);
		assertThat(r.trade().getAmount()).isEqualByComparingTo("0");
		assertThat(r.accountName()).isNull();
		assertThat(countMovements(r.trade())).isZero();
	}

	/** 每股 0 但表單仍送出帳戶（藏起來的欄位）：不留帳戶、不建現金異動。 */
	@Test
	void recordReduction_zeroRefund_ignoresAccount() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));

		CorporateActionResult r = reductions.record(form(500, "0", settlement));

		assertThat(r.trade().getAccountId()).isNull();
		assertThat(countMovements(r.trade())).isZero();
	}

	/** 有退款就要選帳戶。 */
	@Test
	void recordReduction_refundNeedsAccount() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));

		assertThatThrownBy(() -> reductions.record(form(700, "3", null)))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("有退款，請選退款進哪個交割帳戶");
	}

	/** 質押擔保 1,000 股 → 700 股。 */
	@Test
	void recordReduction_scalesCollateral() {
		Loan loan = loans.create(pledgeForm(List.of(line("00662", 1000L, "115.70"))));

		CorporateActionResult r = reductions.record(form(700, "0", null));

		assertThat(loans.collateralOf(loan.getId())).containsEntry(stock00662, 700L);
		assertThat(r.collateralBefore()).isEqualTo(1000L);
		assertThat(r.collateralAfter()).isEqualTo(700L);
	}

	/** 作廢減資：擔保 700 股照 1,000 ÷ 700 乘回 1,000 股（code review 2026-12-19 I-2）。 */
	@Test
	void voidReduction_restoresCollateral() {
		Loan loan = loans.create(pledgeForm(List.of(line("00662", 1000L, "115.70"))));
		CorporateActionResult r = reductions.record(form(700, "0", null));

		VoidResult v = trades.voidTrade(r.trade().getId(), null);

		assertThat(loans.collateralOf(loan.getId())).containsEntry(stock00662, 1000L);
		assertThat(v.collateralBefore()).isEqualTo(700L);
		assertThat(v.collateralAfter()).isEqualTo(1000L);
	}

	/** 擔保縮完不到 1 股：擋下並說明，不會變成資料庫錯誤（code review 2026-12-19 M-1）。 */
	@Test
	void recordReduction_collateralBelowOneShare() {
		loans.create(pledgeForm(List.of(line("00662", 1000L, "115.70"))));
		jdbc.update("UPDATE pledge_collateral SET shares = 1");

		assertThatThrownBy(() -> reductions.record(form(500, "0", null)))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("擔保 1 股 × 500 ÷ 1,000 以後不到 1 股；請先到資金來源頁調整擔保股數再記減資");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade WHERE type = 'CAPITAL_REDUCTION'", Integer.class))
			.isZero();
	}

	/** 檢查：K 要 1～999；每股退還現金 ≥ 0、最多 4 位小數；那天要有持股。 */
	@Test
	void recordReduction_validation() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));

		for (Integer k : new Integer[] { 0, 1000, null }) {
			assertThatThrownBy(() -> reductions.record(form(k, "3", settlement)))
				.isInstanceOf(TradeValidationException.class)
				.hasMessage("每 1,000 股換發幾股要填 1～999 的整數");
		}
		for (String m : new String[] { "-1", "0.00001", null }) {
			assertThatThrownBy(() -> reductions.record(form(700, m, settlement)))
				.isInstanceOf(TradeValidationException.class)
				.hasMessage("每股退還現金要是 0 以上、最多 4 位小數");
		}
		assertThatThrownBy(() -> reductions.record(new ReductionForm(PLEDGE_DAY.minusDays(1), "00662", 700,
				new BigDecimal("3"), settlement)))
			.isInstanceOf(TradeValidationException.class)
			.hasMessage("00662 在 " + PLEDGE_DAY.minusDays(1) + " 沒有持股，不用記減資");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade WHERE type = 'CAPITAL_REDUCTION'", Integer.class))
			.isZero();
	}

	/** 作廢有退款的減資：退款一起作廢，帳戶餘額回到原本。 */
	@Test
	void voidReduction_voidsRefundMovement() {
		trades.create(opening("00662", PLEDGE_DAY, 1000L, "115.70"));
		BigDecimal before = totalAssets.systemBalance(settlement);
		CorporateActionResult r = reductions.record(form(700, "3", settlement));

		trades.voidTrade(r.trade().getId(), null);

		assertThat(totalAssets.systemBalance(settlement)).isEqualByComparingTo(before);
		assertThat(trades.portfolio().positions().get(stock00662).shares()).isEqualTo(1000L);
	}

	private static ReductionForm form(Integer perThousand, String perShare, Long accountId) {
		return new ReductionForm(REDUCTION_DAY, "00662", perThousand, perShare == null ? null : new BigDecimal(perShare),
				accountId);
	}

	private int countMovements(Trade trade) {
		return jdbc.queryForObject("SELECT COUNT(*) FROM cash_movement WHERE trade_id = ?", Integer.class, trade.getId());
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
