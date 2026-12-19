package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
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
import com.sideproject.stockledger.dto.PageNotice;
import com.sideproject.stockledger.dto.TradeForm;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.AutoSplitOutcome;
import com.sideproject.stockledger.entity.AutoSplitRecord;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.entity.SplitKind;
import com.sideproject.stockledger.entity.StockSplitAnnouncement;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.repository.AutoSplitRecordRepository;
import com.sideproject.stockledger.repository.RateSettingRepository;
import com.sideproject.stockledger.repository.SplitAlertDismissalRepository;
import com.sideproject.stockledger.repository.StockPriceRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.repository.StockSplitAnnouncementRepository;
import com.sideproject.stockledger.repository.TradeRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;
import com.sideproject.stockledger.security.CurrentUser;

/**
 * 分割的提醒（spec 4.2-9、DR-072）。跌幅門檻 2026-11-26 生效，所以用 12 月的日期：
 * 0053 在 12/4（五）收 80、12/8（二）收 10（中間週末加一天沒有收盤價），一股拆八股的樣子。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class SplitNoticeReaderTest {

	private static final LocalDate FRIDAY = LocalDate.of(2026, 12, 4);

	private static final LocalDate TUESDAY = LocalDate.of(2026, 12, 8);

	@Autowired
	private AutoSplitRecordRepository records;

	@Autowired
	private StockSplitAnnouncementRepository announcements;

	@Autowired
	private StockRepository stocks;

	@Autowired
	private StockPriceRepository prices;

	@Autowired
	private TradeRepository tradeRepository;

	@Autowired
	private SplitAlertDismissalRepository dismissals;

	@Autowired
	private RateSettingRepository rates;

	@Autowired
	private TradeService trades;

	@Autowired
	private SplitAlertService splitAlerts;

	@Autowired
	private CurrentUser currentUser;

	@Autowired
	private AppUserRepository users;

	@Autowired
	private AppUserDetailsService userDetailsService;

	@Autowired
	private PasswordEncoder encoder;

	@Autowired
	private JdbcTemplate jdbc;

	private Long stock0053;

	@BeforeEach
	void setUp() {
		cleanUp();
		jdbc.update("DELETE FROM cash_movement_revision");
		jdbc.update("DELETE FROM cash_movement");
		jdbc.update("DELETE FROM source_allocation");
		jdbc.update("DELETE FROM trade_revision");
		jdbc.update("DELETE FROM trade");
		jdbc.update("DELETE FROM pledge_collateral");
		jdbc.update("DELETE FROM stock_price");
		jdbc.update("DELETE FROM dividend");
		jdbc.update("DELETE FROM stock");
		if (!users.existsByUsername("sn-amy")) {
			users.save(AppUser.create("sn-amy", encoder.encode("password123"), "sn-amy", Role.USER,
					LocalDateTime.of(2026, 7, 1, 0, 0)));
		}
		UserDetails details = userDetailsService.loadUserByUsername("sn-amy");
		SecurityContextHolder.getContext()
			.setAuthentication(new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities()));
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES "
				+ "('0053', '元大科技市值', 'ETF', 1, NOW())");
		stock0053 = jdbc.queryForObject("SELECT id FROM stock WHERE code = '0053'", Long.class);
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM split_alert_dismissal");
		jdbc.update("DELETE FROM auto_split_record");
		jdbc.update("DELETE FROM stock_split_announcement");
		SecurityContextHolder.clearContext();
	}

	private SplitNoticeReader readerOn(LocalDate day) {
		Clock clock = Clock.fixed(day.atTime(15, 0).atZone(ZoneId.of("Asia/Taipei")).toInstant(),
				ZoneId.of("Asia/Taipei"));
		return new SplitNoticeReader(records, announcements, stocks, prices, tradeRepository, dismissals, rates, clock);
	}

	private Long holdOpening() {
		return trades.create(new TradeForm(TradeType.OPENING, LocalDate.of(2026, 11, 2), "0053", null, 1000L,
				new BigDecimal("80"), null, null, null, List.of())).getId();
	}

	private void price(LocalDate day, String close) {
		jdbc.update("INSERT INTO stock_price (stock_id, trade_date, close_price) VALUES (?, ?, ?)", stock0053, day,
				new BigDecimal(close));
	}

	private StockSplitAnnouncement announce(SplitKind kind, String ratio) {
		return announcements.saveAndFlush(StockSplitAnnouncement.of(stock0053, LocalDate.of(2026, 12, 2), TUESDAY,
				kind, new BigDecimal(ratio), false, StockSplitAnnouncement.SOURCE_TWSE_ETF,
				LocalDateTime.of(2026, 11, 25, 14, 10)));
	}

	/** 自動記的反分割（DR-105）。 */
	@Test
	void recordedReverseSplitNotice() {
		Long tradeId = holdOpening();
		Long id = announce(SplitKind.REVERSE_SPLIT, "0.14285714").getId();
		records.saveAndFlush(AutoSplitRecord.of(currentUser.id(), id, AutoSplitOutcome.RECORDED, tradeId, null,
				LocalDateTime.of(2026, 12, 8, 15, 0)));

		assertThat(readerOn(TUESDAY).notices(currentUser.id())).containsExactly(new PageNotice(
				"系統已自動記錄：0053 7 股併一股（證交所公告，恢復買賣 12/8）", "/stocks#trade-" + tradeId));
	}

	@Test
	void autoRecordedNotice() {
		Long tradeId = holdOpening();
		Long id = announce(SplitKind.SPLIT, "8.00000000").getId();
		records.saveAndFlush(AutoSplitRecord.of(currentUser.id(), id, AutoSplitOutcome.RECORDED, tradeId, null,
				LocalDateTime.of(2026, 12, 8, 15, 0)));

		assertThat(readerOn(TUESDAY).notices(currentUser.id())).containsExactly(new PageNotice(
				"系統已自動記錄：0053 一股拆8股（證交所公告，恢復買賣 12/8）", "/stocks#trade-" + tradeId));
	}

	@Test
	void autoRecordedNoticeExpiresAfter30Days() {
		Long tradeId = holdOpening();
		Long id = announce(SplitKind.SPLIT, "8").getId();
		records.saveAndFlush(AutoSplitRecord.of(currentUser.id(), id, AutoSplitOutcome.RECORDED, tradeId, null,
				LocalDateTime.of(2026, 12, 8, 15, 0)));

		assertThat(readerOn(TUESDAY.plusDays(30)).notices(currentUser.id())).hasSize(1);
		assertThat(readerOn(TUESDAY.plusDays(31)).notices(currentUser.id())).isEmpty();
	}

	@Test
	void needsUserNoticeLinksToPrefilledForm() {
		Long id = announce(SplitKind.PAR_CHANGE, "2.5").getId();
		records.saveAndFlush(AutoSplitRecord.of(currentUser.id(), id, AutoSplitOutcome.NEEDS_USER, null,
				"1 股變 2.5 股，系統只能記 2～100 的整數比例", LocalDateTime.of(2026, 12, 8, 15, 0)));

		assertThat(readerOn(TUESDAY).notices(currentUser.id())).containsExactly(new PageNotice(
				"0053 在 12/8 有面額變更公告，系統沒有自動記：1 股變 2.5 股，系統只能記 2～100 的整數比例",
				"/stocks/split?code=0053&date=2026-12-08"));
	}

	/** 中間隔了週末加一天沒有收盤價：比的是前一個「有收盤價」的交易日。 */
	@Test
	void dropComparesPreviousTradingDay() {
		holdOpening();
		price(FRIDAY, "80");
		price(TUESDAY, "10");

		assertThat(readerOn(TUESDAY).notices(currentUser.id())).containsExactly(new PageNotice(
				"0053 12/8 收盤比前一個交易日跌 88%，可能是分割或除權息，請對照券商 App",
				"/stocks/split?code=0053&date=2026-12-08", "/stocks/split-alerts/dismiss?code=0053&date=2026-12-08"));
	}

	@Test
	void smallDropNoAlert() {
		holdOpening();
		price(FRIDAY, "80");
		price(TUESDAY, "72");

		assertThat(readerOn(TUESDAY).notices(currentUser.id())).isEmpty();
	}

	@Test
	void noAlertWhenNotHeld() {
		price(FRIDAY, "80");
		price(TUESDAY, "10");

		assertThat(readerOn(TUESDAY).notices(currentUser.id())).isEmpty();
	}

	@Test
	void dropAlertHiddenWhenAnnouncementExists() {
		holdOpening();
		price(FRIDAY, "80");
		price(TUESDAY, "10");
		announce(SplitKind.SPLIT, "8");

		assertThat(readerOn(TUESDAY).notices(currentUser.id())).isEmpty();
	}

	@Test
	void dropAlertHiddenAfterDismiss() {
		holdOpening();
		price(FRIDAY, "80");
		price(TUESDAY, "10");

		splitAlerts.dismiss("0053", TUESDAY);

		assertThat(readerOn(TUESDAY).notices(currentUser.id())).isEmpty();
	}

	@Test
	void dropAlertHiddenAfterManualSplit() {
		holdOpening();
		price(FRIDAY, "80");
		price(TUESDAY, "10");
		// 12/8 比真正的今天晚，用一般的記分割會被「日期不能晚於今天」擋下，直接寫入
		jdbc.update("INSERT INTO trade (user_id, type, trade_date, stock_id, shares, amount, voided, created_at) "
				+ "VALUES (?, 'SPLIT', ?, ?, 7000, 0, FALSE, NOW())", currentUser.id(), TUESDAY, stock0053);

		assertThat(readerOn(TUESDAY).notices(currentUser.id())).isEmpty();
	}

	/** 門檻 2026-11-26 才生效：之前的大跌（例如 00662 在 11/17）不提醒。 */
	@Test
	void noAlertBeforeThresholdEffective() {
		holdOpening();
		price(LocalDate.of(2026, 11, 13), "80");
		price(LocalDate.of(2026, 11, 17), "10");

		assertThat(readerOn(LocalDate.of(2026, 11, 17)).notices(currentUser.id())).isEmpty();
	}

}
