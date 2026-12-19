package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.util.List;

import com.sideproject.stockledger.calculator.Projection;

/**
 * 試算頁「報酬計算機」整頁的資料（spec 5.7，DR-102）。
 *
 * @param stock 選了股票才有，否則 null
 * @param suggestedRate 帶入的年化報酬率（%）；不滿一年或算不出來是 null
 * @param projection 推估結果；沒填年化報酬率或輸入有錯是 null
 * @param form 畫面上要顯示的輸入（按「帶入」後年化報酬率已換成帶入的值）
 */
public record ReturnEstimateView(AdjustmentProgress progress, StockReturnView stock, BigDecimal suggestedRate,
		Projection projection, List<StockOption> stocks, ProjectionForm form) {
}
