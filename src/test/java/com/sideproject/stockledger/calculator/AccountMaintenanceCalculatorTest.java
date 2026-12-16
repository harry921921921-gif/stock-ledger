package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

/** 整戶維持率（DR-074）：所有質押的擔保市值合計 ÷ 借款本金合計；全部一起跌多少會到提醒線、追繳線。 */
class AccountMaintenanceCalculatorTest {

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
