package com.sideproject.stockledger.entity;

/** 記帳數字照什麼改成實際金額（DR-092）。資料庫存英文代碼，畫面顯示 label；選 OTHER 時原因寫在修改紀錄。 */
public enum ActualBasis {

	PASSBOOK("照存摺"),
	STATEMENT("照券商對帳單"),
	BANK_NOTICE("照銀行通知"),
	OTHER("其他");

	private final String label;

	ActualBasis(String label) {
		this.label = label;
	}

	public String label() {
		return label;
	}

}
