package com.sideproject.stockledger.entity;

/** 股票交易事件的類型（spec 4.2、6 Trade、設計文件 2026-10-23-stocks 4）。融資買進在之後的階段加入。 */
public enum TradeType {

	OPENING("期初持股"),
	BUY("買進"),
	SELL("賣出"),
	STOCK_DIVIDEND("配股"),
	/** 股票分割（DR-058）：shares 是增加的股數（持股 × (比例 − 1)），金額 0，總成本不變。只能用「股票分割」記。 */
	SPLIT("分割"),
	/** 反分割（DR-105）：shares 是減少的股數（持股 − ⌊持股 ÷ N⌋），金額 0，總成本不變。只能用「分割／反分割」記。 */
	REVERSE_SPLIT("反分割"),
	/**
	 * 減資（DR-105）：shares 是減少的股數（持股 − ⌊持股 × K ÷ 1000⌋），price 是每股退還現金，amount 是退款（可為 0），
	 * 退款大於 0 才有帳戶。總成本扣掉退款（最低 0）。只能用「減資」記。
	 */
	CAPITAL_REDUCTION("減資");

	private final String label;

	TradeType(String label) {
		this.label = label;
	}

	public String label() {
		return label;
	}

	/** 這筆讓持股變多（正）還是變少（負）：賣出、反分割、減資是減少。 */
	public long signedShares(long shares) {
		return this == SELL || this == REVERSE_SPLIT || this == CAPITAL_REDUCTION ? -shares : shares;
	}

	/** 公司事件（分割、反分割、減資）：只能從各自的表單記、不能修改，事件日以前的交易先擋下（DR-058、DR-088、DR-105）。 */
	public boolean isCorporateAction() {
		return this == SPLIT || this == REVERSE_SPLIT || this == CAPITAL_REDUCTION;
	}

}
