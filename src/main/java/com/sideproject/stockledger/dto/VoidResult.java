package com.sideproject.stockledger.dto;

/**
 * 作廢一筆交易的結果，給畫面寫成功訊息。作廢反分割、減資時擔保股數會照比例還原（code review 2026-12-19 I-2、DR-107），
 * 這裡帶那檔股票擔保股數合計的前後；其他交易、沒有質押時前後都是 0。
 *
 * @param collateralBefore 作廢前的擔保股數合計
 * @param collateralAfter 作廢後的擔保股數合計
 */
public record VoidResult(long collateralBefore, long collateralAfter) {

	public static final VoidResult NO_COLLATERAL = new VoidResult(0, 0);

	/** 擔保股數有變（畫面要提醒使用者到資金來源頁確認）。 */
	public boolean collateralChanged() {
		return collateralBefore != collateralAfter;
	}

}
