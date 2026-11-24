package com.sideproject.stockledger.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.calculator.EffectiveRateSelector;
import com.sideproject.stockledger.calculator.RateCandidate;
import com.sideproject.stockledger.entity.AutoSplitOutcome;
import com.sideproject.stockledger.entity.AutoSplitRecord;
import com.sideproject.stockledger.entity.RateKind;
import com.sideproject.stockledger.entity.SplitKind;
import com.sideproject.stockledger.entity.StockSplitAnnouncement;

/** V16（DR-072）：分割公告同一檔同一個恢復買賣日一筆、自動記錄同一個使用者同一筆公告一筆、跌幅門檻 30% 的法定值。 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class AutoSplitSchemaTest {

	private static final LocalDate RESUME = LocalDate.of(2026, 12, 8);

	@Autowired
	private StockSplitAnnouncementRepository announcements;

	@Autowired
	private AutoSplitRecordRepository records;

	@Autowired
	private RateSettingRepository rates;

	@Autowired
	private JdbcTemplate jdbc;

	private Long stockId;

	private Long userId;

	/** 其他測試會 DELETE FROM stock、trade，留下的公告與紀錄會被外鍵擋住，所以用完就清。 */
	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM split_alert_dismissal");
		jdbc.update("DELETE FROM auto_split_record");
		jdbc.update("DELETE FROM stock_split_announcement");
	}

	@BeforeEach
	void setUp() {
		cleanUp();
		jdbc.update("DELETE FROM stock_price");
		jdbc.update("DELETE FROM dividend");
		jdbc.update("DELETE FROM trade_revision");
		jdbc.update("DELETE FROM source_allocation");
		jdbc.update("DELETE FROM trade");
		jdbc.update("DELETE FROM pledge_collateral");
		jdbc.update("DELETE FROM stock");
		jdbc.update("INSERT INTO stock (code, name, kind, market, updated_at) VALUES ('0053', '元大科技市值', 'ETF', 'TWSE', NOW())");
		stockId = jdbc.queryForObject("SELECT id FROM stock WHERE code = '0053'", Long.class);
		userId = jdbc.queryForObject("SELECT MIN(id) FROM app_user", Long.class);
	}

	private StockSplitAnnouncement announcement() {
		return StockSplitAnnouncement.of(stockId, LocalDate.of(2026, 12, 2), RESUME, SplitKind.SPLIT, new BigDecimal("8"),
				false, StockSplitAnnouncement.SOURCE_TWSE_ETF, LocalDateTime.of(2026, 11, 25, 14, 10));
	}

	@Test
	void announcementUniquePerStockAndResumeDate() {
		announcements.saveAndFlush(announcement());
		assertThat(announcements.findByStockIdAndResumeDate(stockId, RESUME)).get()
			.extracting(StockSplitAnnouncement::getRatio)
			.satisfies(r -> assertThat(r).isEqualByComparingTo("8"));

		assertThatThrownBy(() -> announcements.saveAndFlush(announcement()))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void recordUniquePerUserAndAnnouncement() {
		Long id = announcements.saveAndFlush(announcement()).getId();
		LocalDateTime now = LocalDateTime.of(2026, 12, 8, 15, 0);
		records.saveAndFlush(AutoSplitRecord.of(userId, id, AutoSplitOutcome.NOT_HELD, null, null, now));
		assertThat(records.existsByUserIdAndAnnouncementId(userId, id)).isTrue();

		assertThatThrownBy(() -> records
			.saveAndFlush(AutoSplitRecord.of(userId, id, AutoSplitOutcome.NEEDS_USER, null, "x", now)))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void splitAlertDropRateSeeded() {
		var candidates = rates.findVisible(RateKind.SPLIT_ALERT_DROP, userId)
			.stream()
			.map(r -> new RateCandidate(r.getId(), r.getUserId(), r.getEffectiveDate(), r.getValue()))
			.toList();
		assertThat(EffectiveRateSelector.select(candidates, LocalDate.of(2026, 11, 26))).get()
			.extracting(RateCandidate::value)
			.satisfies(v -> assertThat(v).isEqualByComparingTo("0.30"));
	}

}
