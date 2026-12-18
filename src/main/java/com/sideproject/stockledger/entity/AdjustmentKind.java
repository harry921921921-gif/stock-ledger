package com.sideproject.stockledger.entity;

/** 歷史價格調整事件的種類（spec 5.7，DR-101）：除權息、分割、反分割、面額變更、減資。 */
public enum AdjustmentKind {
	EX_RIGHT, SPLIT, REVERSE_SPLIT, PAR_CHANGE, REDUCTION
}
