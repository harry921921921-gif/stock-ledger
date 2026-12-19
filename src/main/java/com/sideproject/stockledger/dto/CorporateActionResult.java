package com.sideproject.stockledger.dto;

import java.math.BigDecimal;

import com.sideproject.stockledger.entity.Trade;

/**
 * 記好一筆公司事件（分割、反分割、減資，DR-058、DR-105）的結果，給畫面寫成功訊息。數字都由 Service 算好。
 *
 * @param trade 記好的交易
 * @param sharesBefore 事件日的持股
 * @param sharesAfter 事件後的持股
 * @param refund 減資退款（分割、反分割是 0）
 * @param accountName 退款進的帳戶名稱（沒有退款是 null）
 * @param collateralBefore 這檔股票擔保股數合計，事件前（沒有質押是 0；DR-107）
 * @param collateralAfter 這檔股票擔保股數合計，事件後
 */
public record CorporateActionResult(Trade trade, long sharesBefore, long sharesAfter, BigDecimal refund,
		String accountName, long collateralBefore, long collateralAfter) {
}
