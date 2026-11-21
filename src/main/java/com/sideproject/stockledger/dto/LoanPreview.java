package com.sideproject.stockledger.dto;

import java.math.BigDecimal;

/**
 * 照表單試算、存好後這筆借款的數字（DR-064，{@code LoanService.previewLoan}）。
 *
 * @param card          和資金來源頁同一段程式算的卡片
 * @param totalPeriods  每月固定還款：共幾期；其他方式為 null
 * @param postedPeriods 每月固定還款：到今天已扣幾期（扣款日在今天以前，含今天）；其他方式為 null
 * @param nextPrincipal 每月固定還款：下一期的本金；沒有下一期或其他方式為 null
 * @param nextInterest  每月固定還款：下一期的利息；沒有下一期或其他方式為 null
 */
public record LoanPreview(LoanCard card, Integer totalPeriods, Integer postedPeriods, BigDecimal nextPrincipal,
		BigDecimal nextInterest) {
}
