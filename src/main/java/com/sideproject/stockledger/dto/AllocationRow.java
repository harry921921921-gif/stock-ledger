package com.sideproject.stockledger.dto;

import java.math.BigDecimal;

/**
 * 資產配置排行的一列：一檔股票，或所有現金帳戶合計的「現金」。
 *
 * @param sharePercent 占總資產 %（到 0.01）；總資產 ≤ 0 時為 null
 */
public record AllocationRow(String name, BigDecimal amount, BigDecimal sharePercent) {
}
