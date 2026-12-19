package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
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
import org.springframework.transaction.support.TransactionTemplate;

import com.sideproject.stockledger.FakeTwseConfig;
import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.calculator.Position;
import com.sideproject.stockledger.dto.CashAccountForm;
import com.sideproject.stockledger.dto.LoanForm;
import com.sideproject.stockledger.dto.NewPledgeLine;
import com.sideproject.stockledger.dto.SplitForm;
import com.sideproject.stockledger.dto.TradeForm;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.CashAccountType;
import com.sideproject.stockledger.entity.Loan;
import com.sideproject.stockledger.entity.LoanOrigin;
import com.sideproject.stockledger.entity.LoanType;
import com.sideproject.stockledger.entity.RepaymentMethod;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.entity.SplitKind;
import com.sideproject.stockledger.entity.StockSplitAnnouncement;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.repository.AutoSplitRecordRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.repository.StockSplitAnnouncementRepository;
import com.sideproject.stockledger.repository.TradeRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;
import com.sideproject.stockledger.security.CurrentUser;

/**
 * 打開頁面時自動記分割（spec 4.2-9、DR-072）。起點設成 2026-08-01、今天固定 2026-09-01，用過去的日期測
 * （記分割的日期不能晚於真正的今天）。00662 在 2026-08-11 停止買賣、08-17 恢復，一股拆五股。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ TestcontainersConfig.class, FakeTwseConfig.class })
class AutoSplitServiceTest {

	private static final LocalDate SINCE = LocalDate.of(2026, 8, 1);

	/** 測試用的反分割起點（真的起點是 2026-12-19，比今天晚的日期不能記交易）。 */
	private static final LocalDate REVERSE_SINCE = LocalDate.of(2026, 8, 10);

	private static final LocalDate PLEDGE_DAY = LocalDate.of(2026, 7, 28);

	private static final LocalDate HALT = LocalDate.of(2026, 8, 11);

	private static final LocalDate RESUME = LocalDate.of(2026, 8, 17);

	@Autowired
	private StockSplitAnnouncementRepository announcements;

	@Autowired
	private AutoSplitRecordRepository records;

	@Autowired
	private StockRepository stocks;

	@Autowired
	private TradeRepository tradeRepository;

	@Autowired
	private TradeService trades;

	@Autowired
	private StockSplitService splits;

	@Autowired
	private LoanService loans;

	@Autowired
	private CashAccountService accounts;

	@Autowired
	private CurrentUser currentUser;

	@Autowired
	private TransactionTemplate transaction;

	@Autowired
	private AppUserRepository users;

	@Autowired
	private AppUserDetailsService userDetailsService;

	@Autowired
	private PasswordEncoder encoder;

	@Autowired
	private JdbcTemplate jdbc;

	private AutoSplitService service;

	private Long stock00662;

	private Long settlement;

	@BeforeEach
	void setUp() {
		cleanUp();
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
		loginAs("as-ben");
		loginAs("as-amy");
		settlement = accounts.create(new CashAccountForm("元大交割戶", CashAccountType.SETTLEMENT, "元大證券")).getId();
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES "
				+ "('00662', '富邦NASDAQ', 'ETF', 1, NOW())");
		stock00662 = jdbc.queryForObject("SELECT id FROM stock WHERE code = '00662'", Long.class);
		Clock clock = Clock.fixed(LocalDateTime.of(2026, 9, 1, 14, 30).atZone(ZoneId.of("Asia/Taipei")).toInstant(),
				ZoneId.of("Asia/Taipei"));
		service = new AutoSplitService(announcements, records, stocks, tradeRepository, trades, splits, currentUser,
				transaction, clock, SINCE, REVERSE_SINCE);
	}

	/** 其他測試會 DELETE FROM stock、trade，留下的公告與紀錄會被外鍵擋住，所以用完就清。 */
	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM auto_split_record");
		jdbc.update("DELETE FROM stock_split_announcement");
		SecurityContextHolder.clearContext();
	}

	private void loginAs(String username) {
		if (!users.existsByUsername(username)) {
			users.save(AppUser.create(username, encoder.encode("password123"), username, Role.USER,
					LocalDateTime.of(2026, 7, 1, 0, 0)));
		}
		UserDetails details = userDetailsService.loadUserByUsername(username);
		SecurityContextHolder.getContext()
			.setAuthentication(new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities()));
	}

	private StockSplitAnnouncement announce(LocalDate resume, SplitKind kind, String ratio) {
		return announcements.saveAndFlush(StockSplitAnnouncement.of(stock00662, resume.minusDays(6), resume, kind,
				new BigDecimal(ratio), false, StockSplitAnnouncement.SOURCE_TWSE_ETF, LocalDateTime.of(2026, 8, 5, 14, 10)));
	}

	private Map<String, Object> recordOf(Long announcementId) {
		return jdbc.queryForMap("SELECT * FROM auto_split_record WHERE announcement_id = ?", announcementId);
	}

	private int splitCount() {
		return jdbc.queryForObject("SELECT COUNT(*) FROM trade WHERE type = 'SPLIT' AND voided = FALSE", Integer.class);
	}

	private long shares() {
		Position p = trades.portfolio().positions().get(stock00662);
		return p == null ? 0 : p.shares();
	}

	private static TradeForm opening(LocalDate date, long shares, String price) {
		return new TradeForm(TradeType.OPENING, date, "00662", null, shares, new BigDecimal(price), null, null, null,
				List.of());
	}

	/** 恢復買賣日前持有 1,000 股：自動記一筆分割，持股 5,000、總成本不變；結果記成「已自動記」並指向那筆交易。 */
	@Test
	void recordsSplitOnResumeDate() {
		trades.create(opening(PLEDGE_DAY, 1000L, "115.70"));
		Long id = announce(RESUME, SplitKind.SPLIT, "5.00000000").getId();

		assertThat(service.applyPending()).isEqualTo(1);

		Position p = trades.portfolio().positions().get(stock00662);
		assertThat(p.shares()).isEqualTo(5000L);
		assertThat(p.cost()).isEqualByComparingTo("115700");
		Map<String, Object> row = recordOf(id);
		assertThat(row).containsEntry("outcome", "RECORDED");
		Long tradeId = ((Number) row.get("trade_id")).longValue();
		assertThat(jdbc.queryForObject("SELECT trade_date FROM trade WHERE id = ?", LocalDate.class, tradeId))
			.isEqualTo(RESUME);
		assertThat(records.findTradeIdsByUserId(currentUser.id())).containsExactly(tradeId);
	}

	/** 重新整理頁面：第二次什麼都不做。 */
	@Test
	void applyTwiceRecordsOnce() {
		trades.create(opening(PLEDGE_DAY, 1000L, "115.70"));
		announce(RESUME, SplitKind.SPLIT, "5");

		service.applyPending();

		assertThat(service.applyPending()).isZero();
		assertThat(splitCount()).isEqualTo(1);
		assertThat(shares()).isEqualTo(5000L);
	}

	/** 使用者作廢自動記的分割：系統不會再記回來。 */
	@Test
	void voidedAutoSplitNotRecordedAgain() {
		trades.create(opening(PLEDGE_DAY, 1000L, "115.70"));
		Long id = announce(RESUME, SplitKind.SPLIT, "5").getId();
		service.applyPending();
		Long tradeId = ((Number) recordOf(id).get("trade_id")).longValue();

		trades.voidTrade(tradeId, "測試作廢");

		assertThat(service.applyPending()).isZero();
		assertThat(shares()).isEqualTo(1000L);
	}

	/** 沒有持股記成「沒有持股」；之後補記恢復買賣日以前的期初持股也不會被自動乘。 */
	@Test
	void notHeldIsRememberedAndNotRetried() {
		Long id = announce(RESUME, SplitKind.SPLIT, "5").getId();

		assertThat(service.applyPending()).isZero();
		assertThat(recordOf(id)).containsEntry("outcome", "NOT_HELD");

		trades.create(opening(PLEDGE_DAY, 5000L, "23.14"));
		assertThat(service.applyPending()).isZero();
		assertThat(shares()).isEqualTo(5000L);
	}

	/** 已經手動記了分割：記成「已經有分割」，不重複記。 */
	@Test
	void manualSplitCountsAsAlreadyRecorded() {
		trades.create(opening(PLEDGE_DAY, 1000L, "115.70"));
		splits.record(new SplitForm(RESUME, "00662", 5, false));
		Long id = announce(RESUME, SplitKind.SPLIT, "5").getId();

		assertThat(service.applyPending()).isZero();

		assertThat(recordOf(id)).containsEntry("outcome", "ALREADY_RECORDED");
		assertThat(splitCount()).isEqualTo(1);
		assertThat(shares()).isEqualTo(5000L);
	}

	/**
	 * 擔保股數已經是分割後的（乘 5 會超過持股）：被手動記分割同一條規則擋下，整個 rollback（沒有分割交易、擔保股數不變），
	 * 記成「要使用者處理」並附原因。
	 */
	@Test
	void blockedByCollateralLeavesNothingChanged() {
		Loan loan = loans.create(pledgeForm(List.of(new NewPledgeLine("00662", 1000L, PLEDGE_DAY,
				new BigDecimal("115.70"), null))));
		trades.create(opening(RESUME.plusDays(3), 4000L, "23.50"));
		loans.setCollateral(loan.getId(), "00662", 5000L);
		Long id = announce(RESUME, SplitKind.SPLIT, "5").getId();

		assertThat(service.applyPending()).isZero();

		Map<String, Object> row = recordOf(id);
		assertThat(row).containsEntry("outcome", "NEEDS_USER");
		assertThat((String) row.get("message")).contains("擔保股數乘上 5 以後超過持股");
		assertThat(splitCount()).isZero();
		assertThat(shares()).isEqualTo(5000L);
		assertThat(loans.collateralOf(loan.getId())).containsEntry(stock00662, 5000L);
	}

	/** 面額變更 1 股變 2.5 股：系統記不了整數以外的比例，要使用者處理。 */
	@Test
	void nonIntegerRatioNeedsUser() {
		trades.create(opening(PLEDGE_DAY, 1000L, "115.70"));
		Long id = announce(RESUME, SplitKind.PAR_CHANGE, "2.5").getId();

		assertThat(service.applyPending()).isZero();

		assertThat(recordOf(id)).containsEntry("outcome", "NEEDS_USER")
			.containsEntry("message", "1 股變 2.5 股，系統只能記 2～100 的整數比例");
		assertThat(splitCount()).isZero();
	}

	/** 反分割照公告自動記（DR-105）：比例 0.14285714 是 7 股併一股，前一天 7,000 股 → 1,000 股。 */
	@Test
	void autoReverseSplit_recorded() {
		trades.create(opening(PLEDGE_DAY, 7000L, "16.40"));
		Long id = announce(RESUME, SplitKind.REVERSE_SPLIT, "0.14285714").getId();

		assertThat(service.applyPending()).isEqualTo(1);

		assertThat(recordOf(id)).containsEntry("outcome", "RECORDED");
		assertThat(shares()).isEqualTo(1000L);
		assertThat(jdbc.queryForObject("SELECT type FROM trade WHERE id = ?", String.class,
				((Number) recordOf(id).get("trade_id")).longValue())).isEqualTo("REVERSE_SPLIT");
	}

	/** 反分割起點以前的公告不自動記（使用者可能已經自己記了）。 */
	@Test
	void autoReverseSplit_beforeReverseSince_needsUser() {
		trades.create(opening(PLEDGE_DAY, 7000L, "16.40"));
		Long id = announce(REVERSE_SINCE.minusDays(1), SplitKind.REVERSE_SPLIT, "0.14285714").getId();

		service.applyPending();

		assertThat(recordOf(id)).containsEntry("outcome", "NEEDS_USER")
			.containsEntry("message", "反分割請用「分割／反分割」表單自己記");
		assertThat(shares()).isEqualTo(7000L);
	}

	/** 恢復買賣當天有交易：一樣不自動記。 */
	@Test
	void autoReverseSplit_tradeOnResumeDay_needsUser() {
		trades.create(opening(PLEDGE_DAY, 7000L, "16.40"));
		trades.create(opening(RESUME, 1000L, "115"));
		Long id = announce(RESUME, SplitKind.REVERSE_SPLIT, "0.14285714").getId();

		service.applyPending();

		assertThat(recordOf(id)).containsEntry("outcome", "NEEDS_USER");
		assertThat(shares()).isEqualTo(8000L);
	}

	/** 比例不是整數股併一股（0.4 是 5 股變 2 股）：不自動記。 */
	@Test
	void autoReverseSplit_nonWholeRatio_needsUser() {
		trades.create(opening(PLEDGE_DAY, 7000L, "16.40"));
		Long id = announce(RESUME, SplitKind.REVERSE_SPLIT, "0.4").getId();

		service.applyPending();

		assertThat(recordOf(id)).containsEntry("outcome", "NEEDS_USER")
			.containsEntry("message", "1 股變 0.4 股，系統只能記 2～100 股併一股");
	}

	/** 恢復買賣當天有這檔的交易：分割會把當天的也乘上比例，系統不自動記。 */
	@Test
	void tradeOnResumeDayNeedsUser() {
		trades.create(opening(PLEDGE_DAY, 1000L, "115.70"));
		trades.create(opening(RESUME, 2000L, "23.50"));
		Long id = announce(RESUME, SplitKind.SPLIT, "5").getId();

		service.applyPending();

		assertThat(recordOf(id)).containsEntry("outcome", "NEEDS_USER");
		assertThat(splitCount()).isZero();
		assertThat(shares()).isEqualTo(3000L);
	}

	/** 起點以前恢復買賣的公告不處理（使用者已經手動記過）。 */
	@Test
	void beforeSinceIgnored() {
		trades.create(opening(LocalDate.of(2026, 7, 1), 1000L, "115.70"));
		announce(LocalDate.of(2026, 7, 20), SplitKind.SPLIT, "5");

		assertThat(service.applyPending()).isZero();

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auto_split_record", Integer.class)).isZero();
		assertThat(shares()).isEqualTo(1000L);
	}

	/** 只處理登入者的：班也持有 00662，艾咪打開頁面只記艾咪的。 */
	@Test
	void otherUsersUnaffected() {
		loginAs("as-ben");
		trades.create(opening(PLEDGE_DAY, 2000L, "115.70"));
		loginAs("as-amy");
		trades.create(opening(PLEDGE_DAY, 1000L, "115.70"));
		announce(RESUME, SplitKind.SPLIT, "5");

		service.applyPending();

		assertThat(shares()).isEqualTo(5000L);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auto_split_record", Integer.class)).isEqualTo(1);
		loginAs("as-ben");
		assertThat(shares()).isEqualTo(2000L);
	}

	private LoanForm pledgeForm(List<NewPledgeLine> rows) {
		return new LoanForm("元大質押0728", LoanType.PLEDGE, "元大證券", LoanOrigin.NEW, null, PLEDGE_DAY,
				new BigDecimal("200000"), new BigDecimal("4.25"), null, settlement, null, null, null,
				PLEDGE_DAY.plusMonths(6), RepaymentMethod.BULLET, null, null, List.of(), null, null, rows);
	}

}
