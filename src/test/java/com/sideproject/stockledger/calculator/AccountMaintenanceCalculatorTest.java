package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

/** 整戶維持率（DR-074）：所有質押的擔保市值合計 ÷ 借款本金合計；全部一起跌多少會到提醒線、追繳線。 */
class AccountMaintenanceCalculatorTest {


	// ---------- 只有一檔跌（C3，DR-090；用 2026-11-25 收盤的整戶資料：擔保 967,090、本金 629,000） ----------

	/** 0050 共 6,000 股 × 90.30 ＝ 541,800：跌 27.57% 到追繳線（跌破 65.41）、跌 4.35% 到提醒線（跌破 86.37）。 */
	@Test
	void singleStockDropAndTriggerPrice() {
		assertThat(AccountMaintenanceCalculator.singleStockDropPercent(bd("967090"), bd("629000"), bd("130"), bd("541800")))
			.contains(bd("27.57"));
		assertThat(AccountMaintenanceCalculator.singleStockTriggerPrice(bd("967090"), bd("629000"), bd("130"), bd("541800"),
				bd("90.30"))).contains(bd("65.41"));
		assertThat(AccountMaintenanceCalculator.singleStockDropPercent(bd("967090"), bd("629000"), bd("150"), bd("541800")))
			.contains(bd("4.35"));
		assertThat(AccountMaintenanceCalculator.singleStockTriggerPrice(bd("967090"), bd("629000"), bd("150"), bd("541800"),
				bd("90.30"))).contains(bd("86.37"));
	}

	/** 00646 3,000 股 × 74.25：只有它跌，跌破 24.46 才追繳。 */
	@Test
	void anotherStockTriggerPrice() {
		assertThat(AccountMaintenanceCalculator.singleStockTriggerPrice(bd("967090"), bd("629000"), bd("130"), bd("222750"),
				bd("74.25"))).contains(bd("24.46"));
	}

	/** 009816 7,000 股 × 13.32 ＝ 93,240：跌到 0 也不會追繳 → 跌幅 ≥ 100%、沒有追繳價。 */
	@Test
	void smallHoldingNeverTriggers() {
		assertThat(AccountMaintenanceCalculator.singleStockDropPercent(bd("967090"), bd("629000"), bd("130"), bd("93240")))
			.hasValueSatisfying(d -> assertThat(d).isGreaterThanOrEqualTo(bd("100")));
		assertThat(AccountMaintenanceCalculator.singleStockTriggerPrice(bd("967090"), bd("629000"), bd("130"), bd("93240"),
				bd("13.32"))).isEmpty();
	}

	/** 整戶已經低於門檻：不用再跌，沒有跌幅也沒有價格。 */
	@Test
	void alreadyBelowHasNoSingleStockDrop() {
		assertThat(AccountMaintenanceCalculator.singleStockDropPercent(bd("800000"), bd("629000"), bd("130"), bd("541800")))
			.isEmpty();
		assertThat(AccountMaintenanceCalculator.singleStockTriggerPrice(bd("800000"), bd("629000"), bd("130"), bd("541800"),
				bd("90.30"))).isEmpty();
	}
	private static BigDecimal bd(String s) {
		return new BigDecimal(s);
	}

	/** 2026-11-25 收盤的真實數字：967,090 ÷ 629,000 ＝ 153.75%。 */
	@Test
	void percentOfWholeAccount() {
		assertThat(AccountMaintenanceCalculator.percent(bd("967090"), bd("629000"))).contains(bd("153.75"));
	}

	@Test
	void noPrincipalMeansNoPercent() {
		assertThat(AccountMaintenanceCalculator.percent(bd("967090"), BigDecimal.ZERO)).isEmpty();
	}

	/** 一起跌 d ＝ 1 − 門檻 × 本金 ÷ 擔保市值；無條件捨去到 0.01%（往保守方向估）。 */
	@Test
	void uniformDropToWarnAndCall() {
		assertThat(AccountMaintenanceCalculator.uniformDropPercent(bd("967090"), bd("629000"), bd("150")))
			.contains(bd("2.43"));
		assertThat(AccountMaintenanceCalculator.uniformDropPercent(bd("967090"), bd("629000"), bd("130")))
			.contains(bd("15.44"));
	}

	/** 已經低於門檻：沒有「還能跌多少」。 */
	@Test
	void alreadyBelowThresholdHasNoDrop() {
		assertThat(AccountMaintenanceCalculator.uniformDropPercent(bd("800000"), bd("629000"), bd("130"))).isEmpty();
	}

	@Test
	void noCollateralHasNoDrop() {
		assertThat(AccountMaintenanceCalculator.uniformDropPercent(BigDecimal.ZERO, bd("629000"), bd("130"))).isEmpty();
	}

	/**
	 * 追繳估算（DR-084）：補回補繳目標 T 要還多少（P − V ÷ T）或多押多少市值（T × P − V），無條件進位到元。
	 * 900,000 ÷ 629,000 ＝ 143.08%，補回 166%：還 86,831.33 → 86,832；多押 1,044,140 − 900,000 ＝ 144,140。
	 */
	@Test
	void topUpToTarget() {
		assertThat(AccountMaintenanceCalculator.repayToReach(bd("900000"), bd("629000"), bd("166")))
			.contains(bd("86832"));
		assertThat(AccountMaintenanceCalculator.collateralToReach(bd("900000"), bd("629000"), bd("166")))
			.contains(bd("144140"));
	}

	/** 已經高於補繳目標：不用補，回 0。 */
	@Test
	void aboveTargetNeedsNothing() {
		assertThat(AccountMaintenanceCalculator.repayToReach(bd("1100000"), bd("629000"), bd("166")))
			.contains(BigDecimal.ZERO);
		assertThat(AccountMaintenanceCalculator.collateralToReach(bd("1100000"), bd("629000"), bd("166")))
			.contains(BigDecimal.ZERO);
	}

	/** 擔保市值 0：要全部還清，或押滿 T × P。 */
	@Test
	void noCollateralMeansRepayAll() {
		assertThat(AccountMaintenanceCalculator.repayToReach(BigDecimal.ZERO, bd("629000"), bd("166")))
			.contains(bd("629000"));
		assertThat(AccountMaintenanceCalculator.collateralToReach(BigDecimal.ZERO, bd("629000"), bd("166")))
			.contains(bd("1044140"));
	}

	@Test
	void noPrincipalHasNoTopUp() {
		assertThat(AccountMaintenanceCalculator.repayToReach(bd("900000"), BigDecimal.ZERO, bd("166"))).isEmpty();
		assertThat(AccountMaintenanceCalculator.collateralToReach(bd("900000"), BigDecimal.ZERO, bd("166"))).isEmpty();
	}

}
