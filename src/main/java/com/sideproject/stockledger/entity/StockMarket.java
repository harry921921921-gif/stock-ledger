package com.sideproject.stockledger.entity;

/** 股票在哪個市場交易（DR-049）：上市（證交所）或上櫃（櫃買中心）。 */
public enum StockMarket {

	TWSE("上市"),
	TPEX("上櫃");

	private final String label;

	StockMarket(String label) {
		this.label = label;
	}

	public String label() {
		return label;
	}

}
