package com.sideproject.stockledger.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

import java.time.Clock;
import java.time.LocalDateTime;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.repository.AppUserRepository;

/** spec 7.3-5、DR-079：展示帳號不受登入鎖定，登入頁顯示它的帳密；其他帳號照常鎖定。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
@TestPropertySource(properties = { "app.demo.username=demo", "app.demo.password=demo-pass-123" })
class DemoLockoutTest {

	private static final String PASSWORD = "password123";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private AppUserRepository users;

	@Autowired
	private PasswordEncoder encoder;

	@Autowired
	private Clock clock;

	@Test
	void demoNeverLocks() throws Exception {
		freshUser("demo");
		for (int i = 0; i < 6; i++) {
			mvc.perform(formLogin("/login").user("demo").password("wrong-password"))
				.andExpect(unauthenticated())
				.andExpect(redirectedUrl("/login?error"));
		}

		mvc.perform(formLogin("/login").user("demo").password(PASSWORD))
			.andExpect(authenticated().withUsername("demo"));

		AppUser user = users.findByUsername("demo").orElseThrow();
		assertThat(user.getFailedLoginCount()).isZero();
		assertThat(user.getLockedUntil()).isNull();
	}

	/** 部署前就被鎖住的展示帳號（例如功能打開前有人亂試）也照樣登得進去。 */
	@Test
	void demoAlreadyLockedStillLogsIn() throws Exception {
		AppUser user = freshUser("demo");
		for (int i = 0; i < AppUser.MAX_FAILED; i++) {
			user.recordLoginFailure(LocalDateTime.now(clock));
		}
		users.save(user);
		assertThat(users.findByUsername("demo").orElseThrow().isLockedAt(LocalDateTime.now(clock))).isTrue();

		mvc.perform(formLogin("/login").user("demo").password(PASSWORD))
			.andExpect(authenticated().withUsername("demo"));
	}

	@Test
	void otherUsersStillLock() throws Exception {
		freshUser("demo-other");
		for (int i = 0; i < AppUser.MAX_FAILED; i++) {
			mvc.perform(formLogin("/login").user("demo-other").password("wrong-password"))
				.andExpect(unauthenticated());
		}

		mvc.perform(formLogin("/login").user("demo-other").password(PASSWORD))
			.andExpect(unauthenticated())
			.andExpect(redirectedUrl("/login?locked"));
	}

	@Test
	void loginPageShowsDemo() throws Exception {
		mvc.perform(get("/login"))
			.andExpect(content().string(Matchers.containsString("展示帳號")))
			.andExpect(content().string(Matchers.containsString(">demo<")))
			.andExpect(content().string(Matchers.containsString("demo-pass-123")));
	}

	/** 同一個測試資料庫裡帳號可能已經存在（別的測試建過），所以先找、找到就解除鎖定。 */
	private AppUser freshUser(String username) {
		AppUser user = users.findByUsername(username)
			.orElseGet(() -> AppUser.create(username, encoder.encode(PASSWORD), username, Role.USER,
					LocalDateTime.now(clock)));
		user.changePassword(encoder.encode(PASSWORD));
		return users.save(user);
	}

}
