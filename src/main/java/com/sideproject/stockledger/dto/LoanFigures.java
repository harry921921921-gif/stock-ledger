package com.sideproject.stockledger.dto;

import java.util.List;

/**
 * 引導借款確認畫面的「照這些資料，系統算出來的數字」（DR-064）：每一列已經轉成畫面上的文字；
 * warnings 是要用紅字提醒的（例如維持率低於提醒線），不擋存檔；errors 是試算時被擋下的
 * （例如銀行 App 的剩餘本金差太多，DR-065），存檔也會被同一個規則擋下，所以確認畫面直接當成錯誤。
 */
public record LoanFigures(List<ConfirmRow> rows, List<String> warnings, List<String> errors) {

	public LoanFigures {
		rows = List.copyOf(rows);
		warnings = List.copyOf(warnings);
		errors = List.copyOf(errors);
	}

	public static LoanFigures none() {
		return new LoanFigures(List.of(), List.of(), List.of());
	}

	public static LoanFigures error(String message) {
		return new LoanFigures(List.of(), List.of(), List.of(message));
	}

	public boolean isEmpty() {
		return rows.isEmpty();
	}

}
