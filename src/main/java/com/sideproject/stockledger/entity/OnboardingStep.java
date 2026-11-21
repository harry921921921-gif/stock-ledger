package com.sideproject.stockledger.entity;

/**
 * 第一次使用引導的進度（spec DR-050）。宣告順序就是前進順序，isAfter 靠 ordinal 比較，不要隨意調換。
 */
public enum OnboardingStep {

	WELCOME("/welcome"), ACCOUNTS("/welcome/accounts"), LOANS("/welcome/loans"), STOCKS("/welcome/stocks"),
	/** DR-063 起引導沒有擔保這一步；保留是因為資料庫 CHECK 和已存的進度可能有這個值。 */
	COLLATERAL("/welcome/done"), DONE("/");

	private final String url;

	OnboardingStep(String url) {
		this.url = url;
	}

	/** 是否比 other 更後面。 */
	public boolean isAfter(OnboardingStep other) {
		return ordinal() > other.ordinal();
	}

	/**
	 * 這一步的網址（登入轉址、頁面提醒的連結都回到這裡，設計文件 3.3）。COLLATERAL 已不使用（DR-063），停在那一步的到完成頁；
	 * 完成就是總覽。放在 enum 上，NoticeService 不用依賴 OnboardingService 也拿得到。
	 */
	public String url() {
		return url;
	}

}
