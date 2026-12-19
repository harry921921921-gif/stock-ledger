package com.sideproject.stockledger.dto;

/**
 * 頁面標題下方的一則提醒（設計文件 2026-10-25-onboarding 3.3）。text 顯示的文字，url 點了前往的位置。
 * actionUrl：同一列右邊的按鈕要 POST 到哪裡，按鈕文字是 actionLabel（跌幅提醒「不是分割」DR-072、減資提醒「我已處理」DR-105）；
 * 沒有按鈕是 null。
 */
public record PageNotice(String text, String url, String actionUrl, String actionLabel) {

	public PageNotice(String text, String url) {
		this(text, url, null, null);
	}

	/** 跌幅提醒（DR-072）：按鈕是「不是分割」。 */
	public PageNotice(String text, String url, String actionUrl) {
		this(text, url, actionUrl, "不是分割");
	}

}
