package com.sideproject.stockledger.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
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
import org.springframework.test.web.servlet.MockMvc;

import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.repository.AppUserRepository;

/** 本機沒設 DEMO_USERNAME：叫 demo 的帳號也照常鎖定，登入頁不出現展示帳號。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class DemoDisabledTest {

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
	void demoNameLocksWhenOff() throws Exception {
		AppUser user = users.findByUsername("demo")
			.orElseGet(() -> AppUser.create("demo", encoder.encode(PASSWORD), "demo", Role.USER,
					LocalDateTime.now(clock)));
		user.changePassword(encoder.encode(PASSWORD));
		users.save(user);

		for (int i = 0; i < AppUser.MAX_FAILED; i++) {
			mvc.perform(formLogin("/login").user("demo").password("wrong-password"))
				.andExpect(unauthenticated());
		}

		mvc.perform(formLogin("/login").user("demo").password(PASSWORD))
			.andExpect(unauthenticated())
			.andExpect(redirectedUrl("/login?locked"));
	}

	@Test
	void loginPageHidesDemo() throws Exception {
		mvc.perform(get("/login"))
			.andExpect(content().string(Matchers.not(Matchers.containsString("展示帳號"))));
	}

}
