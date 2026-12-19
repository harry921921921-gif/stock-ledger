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
import com.sideproject.stockledger.entity.AdjustmentKind;
import com.sideproject.stockledger.entity.AdjustmentSource;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.PriceAdjustmentEvent;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.repository.PriceAdjustmentEventRepository;
import com.sideproject.stockledger.repository.ReductionAlertDismissalRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.repository.TradeRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;
import com.sideproject.stockledger.security.CurrentUser;

/**
 * 減資提醒（spec 4.2-11、DR-105）：持有的股票在官方減資恢復買賣參考價表有一筆，總覽就提醒照股東通知書記一筆減資。
 * 2371 大同 2026-12-23 恢復買賣（前收盤 40.15、參考價 41.73）；時鐘預設 2026-12-30。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class ReductionNoticeReaderTest {

	private static final LocalDate RESUME = LocalDate.of(2026, 12, 23);

	private static final LocalDate TODAY = LocalDate.of(2026, 12, 30);

	@Autowired
	private PriceAdjustmentEventRepository events;

	@Autowired
	private StockRepository stocks;

	@Autowired
	private TradeRepository tradeRepository;

	@Autowired
	private ReductionAlertDismissalRepository dismissals;

	@Autowired
	private CapitalReductionService reductions;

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

	private Long stock2371;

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
		if (!users.existsByUsername("rn-amy")) {
			users.save(AppUser.create("rn-amy", encoder.encode("password123"), "rn-amy", Role.USER,
					LocalDateTime.of(2026, 7, 1, 0, 0)));
		}
		UserDetails details = userDetailsService.loadUserByUsername("rn-amy");
		SecurityContextHolder.getContext()
			.setAuthentication(new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities()));
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) VALUES "
				+ "('2371', '大同', 'STOCK', 1, NOW())");
		stock2371 = jdbc.queryForObject("SELECT id FROM stock WHERE code = '2371'", Long.class);
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM reduction_alert_dismissal");
		jdbc.update("DELETE FROM price_adjustment_event");
		SecurityContextHolder.clearContext();
	}

	/** 恢復買賣前一天持有 1,000 股：顯示提醒，點了去減資表單，右邊是「我已處理」。 */
	@Test
	void heldBeforeResume_showsNotice() {
		hold(RESUME.minusDays(30), 1000);
		PriceAdjustmentEvent e = event(RESUME);

		List<PageNotice> notices = readerOn(TODAY).notices(currentUser.id());

		assertThat(notices).containsExactly(new PageNotice(
				"2371 大同 12/23 恢復買賣（減資：前收盤 40.15、參考價 41.73），請照股東通知書記一筆減資",
				"/stocks/reduction?code=2371&date=2026-12-23",
				"/stocks/reduction-alerts/dismiss?eventId=" + e.getId(), "我已處理"));
	}

	/** 恢復買賣以前沒有持股（當天才買的也不算）：不提醒。 */
	@Test
	void notHeld_noNotice() {
		hold(RESUME, 1000);
		event(RESUME);

		assertThat(readerOn(TODAY).notices(currentUser.id())).isEmpty();
	}

	/** 前後 7 天內已經記了減資：不提醒。 */
	@Test
	void reductionRecordedNearby_noNotice() {
		hold(RESUME.minusDays(30), 1000);
		event(RESUME);
		jdbc.update("INSERT INTO trade (user_id, type, trade_date, stock_id, shares, price, amount, created_at) "
				+ "VALUES (?, 'CAPITAL_REDUCTION', ?, ?, 300, 0, 0, NOW())", currentUser.id(), RESUME.plusDays(2),
				stock2371);

		assertThat(readerOn(TODAY).notices(currentUser.id())).isEmpty();
	}

	/** 按過「我已處理」：不再提醒；重複按也不報錯。 */
	@Test
	void dismissed_noNotice() {
		hold(RESUME.minusDays(30), 1000);
		PriceAdjustmentEvent e = event(RESUME);

		reductions.dismissAlert(e.getId());
		reductions.dismissAlert(e.getId());

		assertThat(readerOn(TODAY).notices(currentUser.id())).isEmpty();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reduction_alert_dismissal", Integer.class)).isOne();
	}

	/** 2026-12-19 以前的減資不提醒（之前的使用者自己處理過了）。 */
	@Test
	void beforeSince_noNotice() {
		hold(LocalDate.of(2026, 11, 1), 1000);
		event(LocalDate.of(2026, 12, 18));

		assertThat(readerOn(LocalDate.of(2026, 12, 20)).notices(currentUser.id())).isEmpty();
	}

	/** 恢復買賣日 30 天後就不再顯示。 */
	@Test
	void after30Days_noNotice() {
		hold(RESUME.minusDays(30), 1000);
		event(RESUME);

		assertThat(readerOn(RESUME.plusDays(30)).notices(currentUser.id())).hasSize(1);
		assertThat(readerOn(LocalDate.of(2027, 1, 23)).notices(currentUser.id())).isEmpty();
	}

	private void hold(LocalDate date, long shares) {
		jdbc.update("INSERT INTO trade (user_id, type, trade_date, stock_id, shares, amount, created_at) "
				+ "VALUES (?, 'OPENING', ?, ?, ?, 40150, NOW())", currentUser.id(), date, stock2371, shares);
	}

	private PriceAdjustmentEvent event(LocalDate date) {
		return events.saveAndFlush(PriceAdjustmentEvent.of(stock2371, date, AdjustmentKind.REDUCTION,
				new BigDecimal("40.1500"), new BigDecimal("41.7300"), AdjustmentSource.TWSE_REDUCTION,
				LocalDateTime.of(2026, 12, 23, 14, 10)));
	}

	private ReductionNoticeReader readerOn(LocalDate day) {
		Clock clock = Clock.fixed(day.atTime(15, 0).atZone(ZoneId.of("Asia/Taipei")).toInstant(),
				ZoneId.of("Asia/Taipei"));
		return new ReductionNoticeReader(events, stocks, tradeRepository, dismissals, clock);
	}

}
