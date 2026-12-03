package com.sideproject.stockledger.entity;

/** 系統對某個使用者、某筆分割公告處理的結果（DR-072）。 */
public enum AutoSplitOutcome {

	/** 已自動記一筆分割。 */
	RECORDED,
	/** 恢復買賣日前一天（含）沒有持股。 */
	NOT_HELD,
	/** 已經有使用者手動記的分割。 */
	ALREADY_RECORDED,
	/** 系統不能自動記（反分割、比例不是整數、被規則擋下），要使用者自己處理。 */
	NEEDS_USER

}
