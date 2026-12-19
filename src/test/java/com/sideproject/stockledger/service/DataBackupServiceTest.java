package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.dto.DataPage;
import com.sideproject.stockledger.dto.RateSettingForm;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.RateKind;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;

/** 設定頁「資料與備份」（DR-067）：上次備份、上次演練、上次匯出與提醒；只有管理者看得到備份與演練。 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class DataBackupServiceTest {

	@Autowired
	private DataBackupService service;

	@Autowired
	private RateSettingService rateSettings;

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

	@BeforeEach
	void setUp() {
		jdbc.update("DELETE FROM backup_log");
		jdbc.update("DELETE FROM rate_setting WHERE user_id IS NOT NULL");
		create("bk-amy", Role.USER);
		create("bk-root", Role.ADMIN);
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
	}

	/** 一般使用者：只有自己的匯出（還沒匯出過的提醒），沒有備份、演練那幾塊。 */
	@Test
	void userSeesOnlyExport() {
		loginAs("bk-amy");

		DataPage page = service.page();

		assertThat(page.lastExport()).isEqualTo("還沒匯出過");
		assertThat(page.exportNotice()).contains("建議每年匯出一次");
		assertThat(page.admin()).isNull();
	}

	/**
	 * 管理者：上次成功的備份（之後失敗的不算）、最近的備份紀錄（新的在前）、最近一次備份失敗的提醒（DR-069）、
	 * 還沒記錄過演練的提醒。
	 */
	@Test
	void adminSeesBackupsAndNotices() {
		LocalDateTime now = LocalDateTime.now(clock);
		insertBackup(now.minusDays(3), "SUCCESS", "stock_manager-old.sql.gz");
		insertBackup(now.minusDays(1), "FAILURE", null);
		loginAs("bk-root");

		DataPage.AdminPart admin = service.page().admin();

		assertThat(admin.lastBackup()).contains("stock_manager-old.sql.gz");
		assertThat(admin.backupNotice()).contains("最近一次備份失敗");
		assertThat(admin.recentBackups()).extracting(DataPage.Row::result).containsExactly("失敗", "成功");
		assertThat(admin.lastDrill()).isEqualTo("還沒記錄過");
		assertThat(admin.drillNotice()).contains("還沒記錄過還原演練");
	}

	/** 備份只在資料有變時才做（DR-069）：上次成功是 10 天前也不提醒。 */
	@Test
	void oldSuccessfulBackupIsNotReminded() {
		insertBackup(LocalDateTime.now(clock).minusDays(10), "SUCCESS", "stock_manager-old.sql.gz");
		loginAs("bk-root");

		assertThat(service.page().admin().backupNotice()).isNull();
	}

	/** 最近有成功的備份、一年內演練過：不提醒。演練的備註寫在上次演練後面。 */
	@Test
	void noNoticeWhenRecent() {
		insertBackup(LocalDateTime.now(clock).minusHours(5), "SUCCESS", "stock_manager-new.sql.gz");
		loginAs("bk-root");
		service.recordDrill("  倒進 restore_drill，交易筆數一樣  ");

		DataPage.AdminPart admin = service.page().admin();

		assertThat(admin.backupNotice()).isNull();
		assertThat(admin.drillNotice()).isNull();
		assertThat(admin.lastDrill()).endsWith("倒進 restore_drill，交易筆數一樣");
	}

	@Test
	void recordDrillNeedsAdminAndShortNote() {
		loginAs("bk-amy");
		assertThatThrownBy(() -> service.recordDrill("x")).isInstanceOf(AccessDeniedException.class);

		loginAs("bk-root");
		assertThatThrownBy(() -> service.recordDrill("字".repeat(501))).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("500");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM backup_log", Integer.class)).isZero();
	}

	/** 匯出過：顯示時間；超過 365 天提醒。 */
	@Test
	void exportOlderThanAYearIsReminded() {
		loginAs("bk-amy");
		Long amy = jdbc.queryForObject("SELECT id FROM app_user WHERE username = 'bk-amy'", Long.class);
		jdbc.update("INSERT INTO backup_log (happened_at, kind, result, file_name, user_id) VALUES (?, 'EXPORT', "
				+ "'SUCCESS', 'a.zip', ?)", LocalDateTime.now(clock).minusDays(400).withNano(0), amy);

		DataPage page = service.page();

		assertThat(page.lastExport()).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}");
		assertThat(page.exportNotice()).contains("超過 365 天沒有匯出");
	}

	/** 匯出提醒天數可以自己設（DR-087）：設 30 天，31 天前匯出就提醒，20 天前不提醒。 */
	@Test
	void backupReminderUsesPersonalDays() {
		loginAs("bk-amy");
		rateSettings.addPersonalVersion(new RateSettingForm(RateKind.BACKUP_REMINDER_DAYS, new BigDecimal("30"),
				LocalDate.now(clock), null));
		Long amy = jdbc.queryForObject("SELECT id FROM app_user WHERE username = 'bk-amy'", Long.class);
		jdbc.update("INSERT INTO backup_log (happened_at, kind, result, file_name, user_id) VALUES (?, 'EXPORT', "
				+ "'SUCCESS', 'a.zip', ?)", LocalDateTime.now(clock).minusDays(31).withNano(0), amy);
		assertThat(service.page().exportNotice()).contains("超過 30 天沒有匯出");

		jdbc.update("UPDATE backup_log SET happened_at = ?", LocalDateTime.now(clock).minusDays(20).withNano(0));
		assertThat(service.page().exportNotice()).isNull();
	}

	private void insertBackup(LocalDateTime at, String result, String file) {
		jdbc.update("INSERT INTO backup_log (happened_at, kind, result, file_name) VALUES (?, 'BACKUP', ?, ?)",
				at.withNano(0), result, file);
	}

	private void loginAs(String username) {
		UserDetails details = userDetailsService.loadUserByUsername(username);
		SecurityContextHolder.getContext().setAuthentication(
				UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
	}

	private void create(String username, Role role) {
		if (!users.existsByUsername(username)) {
			users.save(AppUser.create(username, encoder.encode("password123"), username, role,
					LocalDateTime.now(clock)));
		}
	}

}
