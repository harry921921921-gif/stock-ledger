package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 交易紀錄的一列（含作廢的）。auto：系統自動記的分割（DR-072）。corporateAction：分割、反分割、減資，只能作廢重記、沒有修改（DR-105）。
 * actual：買進、賣出的手續費＋證交稅和系統算的並列（DR-092 第 2 階段），其他類型、作廢的為 null；
 * systemFee、systemTax：系統照當天費率算的手續費、證交稅（就地修改表單對照用），沒有時為 null。
 */
public record TradeRow(Long id, LocalDate date, String typeLabel, String code, String name, long shares,
		BigDecimal price, BigDecimal fee, BigDecimal tax, BigDecimal amount, String accountName, boolean revised,
		boolean voided, boolean auto, ActualCell actual, BigDecimal systemFee, BigDecimal systemTax, boolean corporateAction) {

	/** 賣出：表單多了證交稅與實際入帳。 */
	public boolean sell() {
		return tax != null;
	}

}
