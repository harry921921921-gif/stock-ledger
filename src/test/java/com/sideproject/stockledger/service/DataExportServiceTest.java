package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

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
import com.sideproject.stockledger.dto.CashAccountForm;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.CashAccountType;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;

/** 匯出 CSV（DR-067）：一般使用者只拿得到自己的，管理者可以匯出全部（不含密碼雜湊），每次匯出記一筆。 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class DataExportServiceTest {

	@Autowired
	private DataExportService exports;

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

	@BeforeEach
	void setUp() {
		jdbc.update("DELETE FROM backup_log");
		jdbc.update("DELETE FROM cash_movement_revision");
		jdbc.update("DELETE FROM cash_movement");
		jdbc.update("DELETE FROM source_allocation");
		jdbc.update("DELETE FROM trade_revision");
		jdbc.update("DELETE FROM trade");
		jdbc.update("DELETE FROM pledge_collateral");
		jdbc.update("DELETE FROM rate_setting WHERE user_id IS NOT NULL");
		jdbc.update("DELETE FROM loan");
		jdbc.update("DELETE FROM recurring_item");
		jdbc.update("DELETE FROM cash_account");
		create("ex-amy", Role.USER);
		create("ex-ben", Role.USER);
		create("ex-root", Role.ADMIN);
		loginAs("ex-ben");
		accounts.create(new CashAccountForm("班的祕密帳戶", CashAccountType.BANK_DEMAND, "某銀行"));
		loginAs("ex-amy");
		accounts.create(new CashAccountForm("艾咪交割戶", CashAccountType.SETTLEMENT, "玉山證券"));
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
	}

	/**
	 * 一般使用者：每張個人資料表一個 CSV（BOM、第一列欄位名稱），只有自己的列；沒有 app_user.csv；
	 * 附 README.txt 說明；記一筆 EXPORT。
	 */
	@Test
	void exportMineHasOnlyMyRows() throws IOException {
		DataExportService.Export export = exports.exportMine();

		Map<String, String> files = unzip(export.content());
		assertThat(files.keySet()).containsAll(DataExportService.USER_TABLES.stream().map(t -> t + ".csv").toList())
			.contains("README.txt", "stock.csv", "legal_rate_setting.csv")
			.doesNotContain("app_user.csv");
		String csv = files.get("cash_account.csv");
		assertThat(csv).startsWith(CsvWriter.BOM + "id,");
		assertThat(csv).contains("艾咪交割戶").doesNotContain("班的祕密帳戶");
		assertThat(export.fileName()).matches("stock-ledger-export-\\d{8}-\\d{4}\\.zip");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM backup_log WHERE kind = 'EXPORT' AND result = 'SUCCESS' "
				+ "AND user_id = (SELECT id FROM app_user WHERE username = 'ex-amy')", Integer.class)).isEqualTo(1);
	}

	/** 一般使用者不能匯出全部。 */
	@Test
	void exportAllNeedsAdmin() {
		assertThatThrownBy(() -> exports.exportAll()).isInstanceOf(AccessDeniedException.class);
	}

	/** 管理者匯出全部：每個人的資料都在，多一個 app_user.csv，不含密碼雜湊。 */
	@Test
	void adminExportsEveryoneWithoutPasswordHash() throws IOException {
		loginAs("ex-root");

		Map<String, String> files = unzip(exports.exportAll().content());

		assertThat(files.get("cash_account.csv")).contains("艾咪交割戶").contains("班的祕密帳戶");
		assertThat(files.get("app_user.csv")).contains("ex-amy").doesNotContain("password_hash")
			.doesNotContain("{bcrypt}");
	}

	/**
	 * 防呆：資料庫裡每一張有 user_id 欄位的表都要在匯出清單上。之後新增個人資料表忘了加進匯出，這個測試會失敗。
	 */
	@Test
	void everyPersonalTableIsExported() {
		List<String> personal = jdbc.queryForList("SELECT table_name FROM information_schema.columns "
				+ "WHERE table_schema = DATABASE() AND column_name = 'user_id'", String.class);
		assertThat(DataExportService.USER_TABLES).containsExactlyInAnyOrderElementsOf(personal);
	}

	private static Map<String, String> unzip(byte[] zip) throws IOException {
		Map<String, String> files = new LinkedHashMap<>();
		try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
			ZipEntry e;
			while ((e = in.getNextEntry()) != null) {
				files.put(e.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
			}
		}
		return files;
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
