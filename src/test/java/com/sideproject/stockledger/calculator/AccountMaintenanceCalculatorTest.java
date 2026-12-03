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

}
