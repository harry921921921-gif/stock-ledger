package com.sideproject.stockledger.entity;

/** 分割公告的種類（DR-072）。 */
public enum SplitKind {

	SPLIT("分割"),
	REVERSE_SPLIT("反分割"),
	PAR_CHANGE("面額變更");

	private final String label;

	SplitKind(String label) {
		this.label = label;
	}

	public String label() {
		return label;
	}

}
