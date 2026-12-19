package com.sideproject.stockledger.config;

import java.util.Map;

import jakarta.servlet.DispatcherType;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.ExceptionMappingAuthenticationFailureHandler;
import org.springframework.util.Assert;

import com.sideproject.stockledger.security.AppUserDetailsService;

@Configuration
// 讓 Service 上的 @PreAuthorize 生效：使用者管理在網址和方法兩層都只允許管理者
@EnableMethodSecurity
public class SecurityConfig {

	/** spec 4.10-5：「記住我」有效 30 天。 */
	static final int REMEMBER_ME_SECONDS = 30 * 24 * 3600;

	@Bean
	public SecurityFilterChain securityFilterChain(HttpSecurity http, AppUserDetailsService userDetailsService,
			@Value("${app.remember-me.key}") String rememberMeKey,
			@Value("${app.remember-me.secure-cookie:false}") boolean rememberMeSecureCookie) throws Exception {
		Assert.hasText(rememberMeKey, "請在 .env 設定 REMEMBER_ME_KEY（一長串隨機字元）");

		http
			.authorizeHttpRequests(auth -> auth
				// 錯誤頁要公開：不然逾時後送出登入表單會被導回登入頁，而且登入完會停在 /error
				.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
				.requestMatchers("/login", "/css/**", "/js/**", "/error").permitAll()
				// 首頁（DR-081）：只開放 GET /；沒登入看介紹頁、有登入照舊是總覽，由 HomeController 分流
				.requestMatchers(HttpMethod.GET, "/").permitAll()
				.requestMatchers("/settings/users/**", "/stocks/*/dividends-per-year", "/settings/data/export-all",
						"/settings/data/drill").hasRole("ADMIN")
				.anyRequest().authenticated())
			.formLogin(form -> form
				.loginPage("/login")
				.defaultSuccessUrl("/", false)
				// 鎖定中顯示「請 15 分鐘後再試」；其他失敗一律「帳號或密碼錯誤」，不透露帳號存不存在
				.failureHandler(loginFailureHandler())
				.permitAll())
			// 雜湊 token：cookie 內含帳號、到期時間與簽章；改密碼後舊 cookie 自動失效。
			// 不用 persistent_logins 表，因為它沒有流水號主鍵、預設 schema 還用 TIMESTAMP（違反 spec 7.2）。
			.rememberMe(remember -> {
				remember
					.key(rememberMeKey)
					.tokenValiditySeconds(REMEMBER_ME_SECONDS)
					.userDetailsService(userDetailsService);
				// spec 7.3-3：在 HTTPS 代理後面（profile proxy）才強制 Secure；
				// 本機不呼叫，維持 Spring 預設（依連線是不是 https 決定），否則本機 http 會拿不到 cookie
				if (rememberMeSecureCookie) {
					remember.useSecureCookie(true);
				}
			})
			.logout(logout -> logout
				.logoutSuccessUrl("/login?logout"))
			.exceptionHandling(ex -> ex.accessDeniedHandler(accessDeniedHandler()));
		return http.build();
	}

	/**
	 * 登入頁放太久或程式重啟後，頁面裡的 CSRF token 失效：送出登入時回到登入頁（/login?expired）說明要重新登入，
	 * 不顯示 403「沒有權限」（使用者會以為帳密錯了）。其他拒絕照舊顯示 403 錯誤頁。
	 */
	static AccessDeniedHandler accessDeniedHandler() {
		AccessDeniedHandlerImpl fallback = new AccessDeniedHandlerImpl();
		return (request, response, denied) -> {
			if (denied instanceof CsrfException && "POST".equals(request.getMethod())
					&& (request.getContextPath() + "/login").equals(request.getRequestURI())) {
				response.sendRedirect(request.getContextPath() + "/login?expired");
				return;
			}
			fallback.handle(request, response, denied);
		};
	}

	private static AuthenticationFailureHandler loginFailureHandler() {
		ExceptionMappingAuthenticationFailureHandler handler = new ExceptionMappingAuthenticationFailureHandler();
		handler.setDefaultFailureUrl("/login?error");
		handler.setExceptionMappings(Map.of(LockedException.class.getName(), "/login?locked"));
		return handler;
	}

}
