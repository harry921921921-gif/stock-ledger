package com.sideproject.stockledger.entity;

import java.util.Arrays;
import java.util.List;

/**
 * 費率與門檻的種類（spec 4.5、5.1、5.2）。資料庫存英文代碼，畫面顯示 label。
 * <ul>
 * <li>scope：LEGAL 是法定費率，由 Flyway seed 寫入、所有人共用、使用者不能改；PERSONAL 是每個人自己設定的。</li>
 * <li>unit：RATIO 是比率（0.001425），畫面顯示成百分比；AMOUNT 是金額，畫面顯示成「元」。</li>
 * </ul>
 * 證交稅依商品拆成四種，因為債券 ETF 停徵與當沖減半各有自己的期限。
 * 借款年利率綁定某一筆借款（scope LOAN）；融資利率、維持率門檻在股票階段再加。
 */
public enum RateKind {

	BROKERAGE_FEE_RATE("手續費率上限", Scope.LEGAL, Unit.RATIO),
	SECURITIES_TAX_STOCK("證交稅率（一般股票）", Scope.LEGAL, Unit.RATIO),
	SECURITIES_TAX_ETF("證交稅率（一般 ETF）", Scope.LEGAL, Unit.RATIO),
	SECURITIES_TAX_BOND_ETF("證交稅率（債券 ETF）", Scope.LEGAL, Unit.RATIO),
	SECURITIES_TAX_DAY_TRADE("證交稅率（現股當沖）", Scope.LEGAL, Unit.RATIO),
	NHI_SUPPLEMENT_RATE("二代健保補充保費率", Scope.LEGAL, Unit.RATIO),
	NHI_SUPPLEMENT_THRESHOLD("二代健保單次扣繳門檻", Scope.LEGAL, Unit.AMOUNT),
	BROKERAGE_DISCOUNT("手續費折扣", Scope.PERSONAL, Unit.RATIO),
	MIN_FEE_BOARD_LOT("整股最低手續費", Scope.PERSONAL, Unit.AMOUNT),
	MIN_FEE_ODD_LOT("零股最低手續費", Scope.PERSONAL, Unit.AMOUNT),
	LOAN_ANNUAL_RATE("借款年利率", Scope.LOAN, Unit.RATIO),
	LOAN_MONTHLY_PAYMENT("每月扣款金額", Scope.LOAN, Unit.AMOUNT),
	MAINTENANCE_WARN("維持率提醒線", Scope.LOAN, Unit.RATIO),
	MAINTENANCE_CALL("維持率追繳線", Scope.LOAN, Unit.RATIO),
	/** 追繳後要補回的維持率（DR-084）。 */
	MAINTENANCE_TOPUP("補繳目標", Scope.LOAN, Unit.RATIO),
	/** 新增質押時的預設門檻（DR-086）：沒填就用這裡，每筆借款仍可各自改。 */
	PLEDGE_WARN_DEFAULT("質押預設提醒線", Scope.PERSONAL, Unit.RATIO),
	PLEDGE_CALL_DEFAULT("質押預設追繳線", Scope.PERSONAL, Unit.RATIO),
	PLEDGE_TOPUP_DEFAULT("質押預設補繳目標", Scope.PERSONAL, Unit.RATIO),
	/** 輸入借款年利率時的上限（擋打錯字，DR-097）。 */
	LOAN_RATE_MAX("借款年利率上限", Scope.PERSONAL, Unit.RATIO),
	/** 提醒天數（spec 4.5-5、DR-087）：借款到期前幾天開始提醒（4.8a-5）。 */
	LOAN_DUE_REMINDER_DAYS("借款到期提醒天數", Scope.PERSONAL, Unit.DAYS),
	/** 現金帳戶超過幾天沒對帳要提醒（4.6-7）。 */
	RECONCILE_REMINDER_DAYS("對帳提醒天數", Scope.PERSONAL, Unit.DAYS),
	/** 除息後幾天內還沒記配息就提醒；預設故意放寬，抓晚發或晚記的配息。 */
	DIVIDEND_REMINDER_DAYS("配息未入帳提醒天數", Scope.PERSONAL, Unit.DAYS),
	/** 超過幾天沒匯出 CSV、沒演練還原就提醒（7.2）。 */
	BACKUP_REMINDER_DAYS("匯出與還原演練提醒天數", Scope.PERSONAL, Unit.DAYS),
	/** 一天跌多少以上提醒可能是分割（DR-072）；系統門檻，所有人共用、使用者不能改。 */
	SPLIT_ALERT_DROP("分割提醒跌幅門檻", Scope.LEGAL, Unit.RATIO);

	/** LOAN：綁定某一筆借款的費率（V9 的 loan_id），在資金來源頁設定，不出現在設定頁的費率表。 */
	public enum Scope {
		LEGAL, PERSONAL, LOAN
	}

	/** RATIO 比率（畫面是百分比）、AMOUNT 金額（元）、DAYS 天數（整數天，DR-087）。 */
	public enum Unit {
		RATIO, AMOUNT, DAYS
	}

	private final String label;
	private final Scope scope;
	private final Unit unit;

	RateKind(String label, Scope scope, Unit unit) {
		this.label = label;
		this.scope = scope;
		this.unit = unit;
	}

	/** 使用者可以自己新增版本的種類（設定頁下拉選單）。 */
	public static List<RateKind> personalKinds() {
		return Arrays.stream(values()).filter(k -> k.scope == Scope.PERSONAL).toList();
	}

	public boolean isLegal() {
		return scope == Scope.LEGAL;
	}

	public String label() {
		return label;
	}

	public Scope scope() {
		return scope;
	}

	public Unit unit() {
		return unit;
	}

}
