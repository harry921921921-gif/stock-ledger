package com.sideproject.stockledger.dto;

import java.util.List;

/**
 * 引導借款確認畫面的「照這些資料，系統算出來的數字」（DR-064）：每一列已經轉成畫面上的文字；
 * warnings 是要用紅字提醒的（例如維持率低於提醒線），不擋存檔。
 */
public record LoanFigures(List<ConfirmRow> rows, List<String> warnings) {

	public LoanFigures {
		rows = List.copyOf(rows);
		warnings = List.copyOf(warnings);
	}

	public static LoanFigures none() {
		return new LoanFigures(List.of(), List.of());
	}

	public boolean isEmpty() {
		return rows.isEmpty();
	}

}
