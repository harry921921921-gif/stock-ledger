package com.sideproject.stockledger.entity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import com.sideproject.stockledger.entity.RateKind.Scope;
import com.sideproject.stockledger.entity.RateKind.Unit;

/** 費率種類的分類決定了「誰能改」（法定 vs 個人）和「畫面怎麼顯示」（百分比 vs 元）。 */
class RateKindTest {

	@Test
	void legalKindsAreSharedAndCannotBeEditedByUsers() {
		assertThat(kindsWith(Scope.LEGAL)).containsExactlyInAnyOrder(
				RateKind.BROKERAGE_FEE_RATE,
				RateKind.SECURITIES_TAX_STOCK,
				RateKind.SECURITIES_TAX_ETF,
				RateKind.SECURITIES_TAX_BOND_ETF,
				RateKind.SECURITIES_TAX_DAY_TRADE,
				RateKind.NHI_SUPPLEMENT_RATE,
				RateKind.NHI_SUPPLEMENT_THRESHOLD,
				// 分割提醒跌幅門檻（DR-072）：系統門檻，所有人共用
				RateKind.SPLIT_ALERT_DROP);
	}

	@Test
	void personalKinds() {
		assertThat(kindsWith(Scope.PERSONAL)).containsExactlyInAnyOrder(
				RateKind.BROKERAGE_DISCOUNT,
				RateKind.MIN_FEE_BOARD_LOT,
				RateKind.MIN_FEE_ODD_LOT,
				// 質押預設門檻（v1.35，DR-086：會變動的數字都要能在設定頁改）
				RateKind.PLEDGE_WARN_DEFAULT,
				RateKind.PLEDGE_CALL_DEFAULT,
				RateKind.PLEDGE_TOPUP_DEFAULT,
				// 借款年利率上限（v1.42，DR-097：使用者 2026-12-17 同意搬到設定頁）
				RateKind.LOAN_RATE_MAX,
				// 提醒天數（v1.36，DR-087）
				RateKind.LOAN_DUE_REMINDER_DAYS,
				RateKind.RECONCILE_REMINDER_DAYS,
				RateKind.DIVIDEND_REMINDER_DAYS,
				RateKind.BACKUP_REMINDER_DAYS);
	}

	@Test
	void daysKindsAreReminders() {
		assertThat(Arrays.stream(RateKind.values()).filter(k -> k.unit() == Unit.DAYS)).containsExactlyInAnyOrder(
				RateKind.LOAN_DUE_REMINDER_DAYS,
				RateKind.RECONCILE_REMINDER_DAYS,
				RateKind.DIVIDEND_REMINDER_DAYS,
				RateKind.BACKUP_REMINDER_DAYS);
	}

	@Test
	void personalKindsListMatchesScope() {
		assertThat(RateKind.personalKinds()).containsExactly(kindsWith(Scope.PERSONAL));
		assertThat(RateKind.SECURITIES_TAX_STOCK.isLegal()).isTrue();
		assertThat(RateKind.BROKERAGE_DISCOUNT.isLegal()).isFalse();
	}

	@Test
	void amountKindsAreShownInDollars() {
		assertThat(Arrays.stream(RateKind.values()).filter(k -> k.unit() == Unit.AMOUNT)).containsExactlyInAnyOrder(
				RateKind.NHI_SUPPLEMENT_THRESHOLD,
				RateKind.MIN_FEE_BOARD_LOT,
				RateKind.MIN_FEE_ODD_LOT,
				RateKind.LOAN_MONTHLY_PAYMENT);
	}

	/** 資料庫 kind 欄位是 VARCHAR(40)（Task 6），名稱不能超過。 */
	@Test
	void namesFitDatabaseColumn() {
		assertThat(RateKind.values()).allSatisfy(k -> assertThat(k.name().length()).isLessThanOrEqualTo(40));
	}

	@Test
	void everyKindHasChineseLabel() {
		assertThat(RateKind.values()).allSatisfy(k -> assertThat(k.label()).isNotBlank());
	}

	private static RateKind[] kindsWith(Scope scope) {
		return Arrays.stream(RateKind.values()).filter(k -> k.scope() == scope).toArray(RateKind[]::new);
	}

}
