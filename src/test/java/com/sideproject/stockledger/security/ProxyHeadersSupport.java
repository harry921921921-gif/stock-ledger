package com.sideproject.stockledger.security;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * spec 7.3-3 的測試工具：用真正的 HTTP 連線打到內嵌 Tomcat（不用 MockMvc），
 * 因為 forward headers 由 Tomcat 處理，MockMvc 不會經過那一層。
 * 每個請求都帶 {@code X-Forwarded-Proto: https}，模擬 Caddy 解開 HTTPS 後轉進來的樣子。
 */
final class ProxyHeadersSupport {

	private static final Pattern CSRF = Pattern.compile("name=\"_csrf\"\\s+value=\"([^\"]+)\"");

	private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
	private final int port;

	ProxyHeadersSupport(int port) {
		this.port = port;
	}

	HttpResponse<String> getAsIfHttps(String path) throws Exception {
		return client.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
	}

	/** 先打開登入頁拿 session 與 CSRF token，再勾「記住我」送出登入；回傳登入那一次的回應。 */
	HttpResponse<String> loginAsIfHttps(String username, String password) throws Exception {
		HttpResponse<String> loginPage = getAsIfHttps("/login");
		Matcher csrf = CSRF.matcher(loginPage.body());
		if (!csrf.find()) {
			throw new IllegalStateException("登入頁找不到 CSRF token");
		}
		String sessionCookie = cookieValue(loginPage.headers().allValues("Set-Cookie"), "JSESSIONID");
		String form = "username=" + encode(username) + "&password=" + encode(password) + "&_csrf="
				+ encode(csrf.group(1)) + "&remember-me=on";
		HttpRequest post = request("/login")
			.header("Content-Type", "application/x-www-form-urlencoded")
			.header("Cookie", "JSESSIONID=" + sessionCookie)
			.POST(HttpRequest.BodyPublishers.ofString(form))
			.build();
		return client.send(post, HttpResponse.BodyHandlers.ofString());
	}

	static String setCookieHeader(HttpResponse<?> response, String name) {
		return response.headers()
			.allValues("Set-Cookie")
			.stream()
			.filter(header -> header.startsWith(name + "="))
			.findFirst()
			.orElseThrow(() -> new AssertionError("回應沒有設定 cookie " + name));
	}

	private HttpRequest.Builder request(String path) {
		return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
			.header("X-Forwarded-Proto", "https");
	}

	private static String cookieValue(List<String> setCookies, String name) {
		return setCookies.stream()
			.filter(header -> header.startsWith(name + "="))
			.map(header -> header.substring(name.length() + 1, header.indexOf(';')))
			.findFirst()
			.orElseThrow(() -> new IllegalStateException("登入頁沒有設定 " + name));
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

}
