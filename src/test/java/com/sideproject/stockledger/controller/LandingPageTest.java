package com.sideproject.stockledger.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.time.Clock;
import java.time.LocalDateTime;

import jakarta.servlet.http.Cookie;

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

/** spec 第 3 節「首頁」、DR-081：沒登入打開 / 看到首頁；已登入照舊是總覽。沒設展示帳號。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class LandingPageTest {

	private static final String PASSWORD = "password123";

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
		if (!users.existsByUsername("lp-amy")) {
			users.save(AppUser.create("lp-amy", encoder.encode(PASSWORD), "lp-amy", Role.USER,
					LocalDateTime.now(clock)));
		}
		jdbc.update("UPDATE app_user SET onboarding_step = 'DONE' WHERE username = 'lp-amy'");
	}

	@Test
	void anonymousSeesLanding() throws Exception {
		mvc.perform(get("/"))
			.andExpect(status().isOk())
			.andExpect(view().name("landing/index"))
			.andExpect(content().string(containsString("民眾版")))
			.andExpect(content().string(containsString("專業版")))
			.andExpect(content().string(containsString("href=\"/login\"")));
	}

	@Test
	void landingHidesDemoWhenOff() throws Exception {
		mvc.perform(get("/"))
			.andExpect(content().string(not(containsString("展示帳號"))));
	}

	@Test
	void loginPageLinksBackHome() throws Exception {
		mvc.perform(get("/login"))
			.andExpect(content().string(containsString("href=\"/\"")))
			.andExpect(content().string(containsString("回首頁")));
	}

	@Test
	void otherPagesStillNeedLogin() throws Exception {
		for (String url : new String[] { "/stocks", "/settings", "/funding" }) {
			mvc.perform(get(url)).andExpect(redirectedUrl("/login"));
		}
	}

	@Test
	@WithUserDetails(value = "lp-amy", setupBefore = TestExecutionEvent.TEST_EXECUTION)
	void loggedInUserSeesOverview() throws Exception {
		mvc.perform(get("/"))
			.andExpect(view().name("overview/index"))
			.andExpect(content().string(containsString("淨資產")))
			.andExpect(content().string(not(containsString("專業版"))));
	}

	/** 用「記住我」回來的人只帶 cookie、沒有 session，也要看到總覽，不是首頁。 */
	@Test
	void rememberedUserSeesOverview() throws Exception {
		Cookie rememberMe = mvc.perform(post("/login")
				.param("username", "lp-amy")
				.param("password", PASSWORD)
				.param("remember-me", "on")
				.with(csrf()))
			.andExpect(authenticated())
			.andReturn().getResponse().getCookie("remember-me");
		assertThat(rememberMe).isNotNull();

		mvc.perform(get("/").cookie(rememberMe))
			.andExpect(view().name("overview/index"))
			.andExpect(content().string(containsString("淨資產")));
	}

}
