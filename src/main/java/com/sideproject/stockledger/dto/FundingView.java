package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 資金來源頁（spec 第 3 節第 4 頁、設計文件 7）。
 *
 * @param totalDebt           總負債：所有借款今天的剩餘本金
 * @param weightedRatePercent 加權平均利率（%，到 0.01）；沒有未還清的借款時為 null
 * @param monthInterest       本月利息（應計，整數元）
 * @param notices             標題下方的提醒
 * @param account             券商整戶維持率（DR-074）；沒有可以算維持率的質押時為 null
 */
public record FundingView(BigDecimal totalDebt, BigDecimal weightedRatePercent, BigDecimal monthInterest,
		List<LoanCard> loans, List<PageNotice> notices, AccountMaintenance account) {
}
