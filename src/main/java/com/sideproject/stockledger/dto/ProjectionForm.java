package com.sideproject.stockledger.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * 報酬計算機的輸入（spec 5.7，DR-102）。都是選填：只按「帶入」時只有股票。
 * 年化報酬率 −99.99～100（%）；持有年數 1～50，沒填是 20；單筆、每月定期定額各 0～1 兆元，有填年化報酬率時至少一個大於 0。
 */
public record ProjectionForm(
		String stockCode,
		@DecimalMin(value = "-99.99", message = "年化報酬率要在 -99.99% 到 100% 之間")
		@DecimalMax(value = "100", message = "年化報酬率要在 -99.99% 到 100% 之間") BigDecimal ratePercent,
		@Min(value = 1, message = "持有年數要在 1 到 50 年之間")
		@Max(value = 50, message = "持有年數要在 1 到 50 年之間") Integer years,
		@DecimalMin(value = "0", message = "金額不能是負數")
		@DecimalMax(value = "1000000000000", message = "金額最多 1 兆元") BigDecimal lump,
		@DecimalMin(value = "0", message = "金額不能是負數")
		@DecimalMax(value = "1000000000000", message = "金額最多 1 兆元") BigDecimal monthly) {

	public static final int DEFAULT_YEARS = 20;

	public ProjectionForm {
		stockCode = stockCode == null || stockCode.isBlank() ? null : stockCode.strip();
		years = years == null ? DEFAULT_YEARS : years;
	}

	public static ProjectionForm empty() {
		return new ProjectionForm(null, null, null, null, null);
	}

	/** 有填年化報酬率才要推估，這時單筆和定期定額至少一個大於 0。 */
	@AssertTrue(message = "單筆和定期定額至少填一個")
	public boolean isAmountGiven() {
		return ratePercent == null || positive(lump) || positive(monthly);
	}

	/** 年化報酬率換成帶入的值（其他欄位不變）。 */
	public ProjectionForm withRate(BigDecimal rate) {
		return new ProjectionForm(stockCode, rate, years, lump, monthly);
	}

	private static boolean positive(BigDecimal value) {
		return value != null && value.signum() > 0;
	}

}
