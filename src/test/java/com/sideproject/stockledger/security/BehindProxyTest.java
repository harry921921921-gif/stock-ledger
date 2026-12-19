package com.sideproject.stockledger.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.LocalDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.repository.AppUserRepository;

/**
 * spec 7.3-3：雲端的 app 在 Caddy 後面（profile proxy 打開）。
 * Caddy 用 http 轉進來，但會附上 X-Forwarded-Proto: https；app 要據此知道使用者其實用 https 連線。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({ "test", "proxy" })
@Import(TestcontainersConfig.class)
class BehindProxyTest {

	private static final String PASSWORD = "password123";

	@LocalServerPort
	private int port;

	@Autowired
	private AppUserRepository users;

	@Autowired
	private PasswordEncoder encoder;

	@Autowired
	private Clock clock;

	@BeforeEach
	void createUser() {
		if (!users.existsByUsername("proxyuser")) {
			users.save(AppUser.create("proxyuser", encoder.encode(PASSWORD), "proxyuser", Role.USER,
					LocalDateTime.now(clock)));
		}
	}

	@Test
	void redirectToLoginStaysOnHttps() throws Exception {
		HttpResponse<String> response = new ProxyHeadersSupport(port).getAsIfHttps("/settings");

		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(response.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).startsWith("https://").endsWith("/login"));
	}

	@Test
	void loginCookiesAreSecure() throws Exception {
		HttpResponse<String> response = new ProxyHeadersSupport(port).loginAsIfHttps("proxyuser", PASSWORD);

		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(response.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).startsWith("https://"));
		assertThat(ProxyHeadersSupport.setCookieHeader(response, "JSESSIONID")).containsIgnoringCase("; Secure");
		assertThat(ProxyHeadersSupport.setCookieHeader(response, "remember-me")).containsIgnoringCase("; Secure");
	}

}
