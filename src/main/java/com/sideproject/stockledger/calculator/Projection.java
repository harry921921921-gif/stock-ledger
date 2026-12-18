package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;

/**
 * 報酬計算機的推估結果（spec 5.7）。
 *
 * @param invested 投入本金（元）
 * @param value 推估資產（元，HALF_UP）
 * @param gain 推估獲利 ＝ 推估資產 − 投入本金
 * @param totalReturnPercent 總報酬率（%）＝ 獲利 ÷ 投入本金 × 100，HALF_UP 到小數 2 位
 */
public record Projection(BigDecimal invested, BigDecimal value, BigDecimal gain, BigDecimal totalReturnPercent) {
}
