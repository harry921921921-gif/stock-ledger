package com.sideproject.stockledger.dto;

import java.math.BigDecimal;

/**
 * 股票頁持股表的一列（spec 第 3 節第 3 頁）。數字都由 TradeService 算好。
 *
 * @param averageCost        平均成本（含手續費，到 0.01）
 * @param price              最新收盤價；還沒有股價為 null
 * @param marketValue        市值（整數元）；沒有股價時為 null
 * @param unrealized         帳面損益；沒有股價時為 null
 * @param returnPercent      股票報酬率（%）；沒有股價時為 null
 * @param totalReturnPercent 含息總報酬率（%）；沒有股價時為 null
 * @param dividends          累計已領配息
 * @param annualDividend     預估年配息；沒有除息資料或年配息次數時為 null
 * @param dividendsPerYear   年配息次數：管理者手動設定的優先，否則系統數過去 12 個月（DR-093）；都沒有為 null
 * @param sources            資金來源，例如「自有 40%、玉山質押 60%」
 * @param pledgedShares      質押中的擔保股數（還在質押中的借款合計；沒有為 0）
 * @param marketTag     上櫃股票是「上櫃」，上市是 null（只標上櫃，DR-049）
 * @param outlook       預估年配息的展開列（DR-093）
 * @param annualized    年化報酬率 XIRR（DR-100）
 */
public record HoldingRow(Long stockId, String code, String name, long shares, BigDecimal averageCost,
		BigDecimal cost, BigDecimal price, BigDecimal marketValue, BigDecimal unrealized, BigDecimal returnPercent,
		BigDecimal totalReturnPercent, BigDecimal dividends, BigDecimal annualDividend, Integer dividendsPerYear,
		String sources, long pledgedShares, String marketTag, DividendOutlook outlook, AnnualizedReturn annualized) {
}
