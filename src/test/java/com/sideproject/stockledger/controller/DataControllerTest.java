package com.sideproject.stockledger.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.LocalDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.test.context.support.TestExecutionEvent;
import org.springframework.security.test.context.support.WithUserDetails;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.repository.AppUserRepository;

/** 設定頁「資料與備份」（DR-067）：一般使用者只看得到匯出；管理者的網址一般使用者打不開。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class DataControllerTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private AppUserRepository users;

	@Autowired
	private PasswordEncoder encoder;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private Clock clock;

	@BeforeEach
	void setUp() {
		jdbc.update("DELETE FROM backup_log");
		createIfMissing("dc-boss", Role.ADMIN);
		createIfMissing("dc-amy", Role.USER);
	}

	@Test
	@WithUserDetails(value = "dc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void userSeesExportOnly() throws Exception {
		mvc.perform(get("/settings"))
			.andExpect(content().string(containsString("/settings/data")));
		mvc.perform(get("/settings/data"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("下載我的資料（zip）")))
			.andExpect(content().string(containsString("還沒匯出過")))
			.andExpect(content().string(not(containsString("還原演練"))))
			.andExpect(content().string(not(containsString("匯出全部使用者"))));
	}

	/** 設定頁「我的期初資料」（G4，DR-089）：設定首頁有連結，頁面有對帳表的標題。 */
	@Test
	@WithUserDetails(value = "dc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void openingDataPage() throws Exception {
		mvc.perform(get("/settings"))
			.andExpect(content().string(containsString("/settings/opening")));
		mvc.perform(get("/settings/opening"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("我的期初資料")));
	}

	/** 下載：zip、附件檔名；要 CSRF。 */
	@Test
	@WithUserDetails(value = "dc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void exportDownloadsZip() throws Exception {
		mvc.perform(post("/settings/data/export")).andExpect(status().isForbidden());

		byte[] zip = mvc.perform(post("/settings/data/export").with(csrf()))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Type", "application/zip"))
			.andExpect(header().string("Content-Disposition", startsWith("attachment; filename=\"stock-ledger-export-")))
			.andReturn()
			.getResponse()
			.getContentAsByteArray();
		assertThat(zip).startsWith('P', 'K');
	}

	/** 一般使用者打不開管理者的網址（SecurityConfig 擋下，Service 的 @PreAuthorize 也會擋）。 */
	@Test
	@WithUserDetails(value = "dc-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void adminUrlsForbiddenForUser() throws Exception {
		mvc.perform(post("/settings/data/export-all").with(csrf())).andExpect(status().isForbidden());
		mvc.perform(post("/settings/data/drill").param("note", "x").with(csrf())).andExpect(status().isForbidden());
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM backup_log", Integer.class)).isZero();
	}

	/** 管理者：看得到備份、演練、匯出全部；記下演練後回到同一頁並顯示。 */
	@Test
	@WithUserDetails(value = "dc-boss", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void adminRecordsDrill() throws Exception {
		mvc.perform(get("/settings/data"))
			.andExpect(content().string(containsString("還沒有成功的備份紀錄")))
			.andExpect(content().string(containsString("下載全部使用者的資料（zip）")));

		mvc.perform(post("/settings/data/drill").param("note", "筆數一樣").with(csrf()))
			.andExpect(redirectedUrl("/settings/data"))
			.andExpect(flash().attribute("message", "已記下今天做過還原演練"));
		mvc.perform(get("/settings/data")).andExpect(content().string(containsString("筆數一樣")));

		mvc.perform(post("/settings/data/drill").param("note", "字".repeat(501)).with(csrf()))
			.andExpect(flash().attribute("error", "備註最多 500 個字"));

		mvc.perform(post("/settings/data/export-all").with(csrf()))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Disposition", containsString("stock-ledger-all-users-")));
	}

	private void createIfMissing(String username, Role role) {
		if (!users.existsByUsername(username)) {
			users.save(AppUser.create(username, encoder.encode("password123"), username, role,
					LocalDateTime.now(clock)));
		}
	}

}
