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
 * spec 7.3-3：本機（沒開 profile proxy）不受影響。
 * 就算有人自己送 X-Forwarded-Proto 也不採信，cookie 不加 Secure（本機是 http，加了會登不進去）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class NotBehindProxyTest {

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
		if (!users.existsByUsername("localuser")) {
			users.save(AppUser.create("localuser", encoder.encode(PASSWORD), "localuser", Role.USER,
					LocalDateTime.now(clock)));
		}
	}

	@Test
	void forwardedProtoIgnored() throws Exception {
		HttpResponse<String> response = new ProxyHeadersSupport(port).getAsIfHttps("/settings");

		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(response.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).startsWith("http://"));
	}

	@Test
	void loginCookiesNotSecure() throws Exception {
		HttpResponse<String> response = new ProxyHeadersSupport(port).loginAsIfHttps("localuser", PASSWORD);

		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(ProxyHeadersSupport.setCookieHeader(response, "JSESSIONID")).doesNotContainIgnoringCase("secure");
		assertThat(ProxyHeadersSupport.setCookieHeader(response, "remember-me")).doesNotContainIgnoringCase("secure");
	}

}
