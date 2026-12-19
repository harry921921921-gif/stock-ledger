package com.sideproject.stockledger.security;

import java.util.Objects;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.sideproject.stockledger.entity.AppUser;

/**
 * 雲端展示站的展示帳號（spec 7.3-5、DR-079）。
 * 帳密來自環境變數 DEMO_USERNAME／DEMO_PASSWORD，只在雲端設定；本機沒設時整個功能關閉，行為和以前一樣。
 * 這裡只是開關與帳密，不碰資料庫：展示帳號本身由管理者在設定頁建立。
 */
@Component
public class DemoAccount {

	private final String username;
	private final String password;

	public DemoAccount(@Value("${app.demo.username:}") String username,
			@Value("${app.demo.password:}") String password) {
		this.username = AppUser.normalizeUsername(username);
		this.password = password;
	}

	public boolean enabled() {
		return username != null && !username.isBlank();
	}

	/** 帳號比對規則和登入一樣（AppUser.normalizeUsername）；功能關閉時一律不是展示帳號。 */
	public boolean isDemo(String rawUsername) {
		return enabled() && Objects.equals(username, AppUser.normalizeUsername(rawUsername));
	}

	public String username() {
		return username;
	}

	public String password() {
		return password;
	}

}
