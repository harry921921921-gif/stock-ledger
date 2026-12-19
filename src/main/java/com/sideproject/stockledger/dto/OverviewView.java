package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import com.sideproject.stockledger.calculator.MonthlyNetWorthChange;

/**
 * 總覽頁（spec 第 3 節第 1 頁；DR-073 A 終端機版面）。數字、圖表的比例與位置都由 OverviewService 算好，模板只顯示。
 *
 * @param month              淨資產變動顯示的月份
 * @param previousMonth      上一個月（切換用）
 * @param nextMonth          下一個月；已經是本月時為 null
 * @param stockAnnualized    股票整體的年化報酬率 XIRR（DR-100）
 * @param stockReturnPercent 股票報酬率（%）；沒有持股或股價時為 null。v1 沒有融資，自備款報酬率等於它（spec 5.4）
 * @param loanNetGain        所有借款的借款淨賺合計；沒有借款時為 null
 * @param weightedRatePercent 加權平均利率（%）；沒有未還清的借款時為 null
 * @param leveragePercent    槓桿比例 ＝ 總負債 ÷ 總資產（%）；總資產 ≤ 0 時為 null
 * @param account            券商整戶維持率（DR-074）；沒有可以算維持率的質押時為 null
 * @param nextPayment        最近一筆要扣款／繳息的借款；沒有時為 null
 * @param assetRing          資產組成圓環：股票、現金
 * @param fundingRing        總資產由誰出錢：每筆還沒還清的借款＋淨資產
 * @param holdingRing        持股比例圓環（有市值的持股，市值大的在前）
 * @param changeItems        本月淨資產變動拆解的每一項（名稱與金額）
 * @param flows              本月資金移動（只改變資產形式的事件）
 * @param holdings           持股報酬表（同股票頁）
 * @param dueReminders       到期提醒
 * @param notices            標題下方的提醒（只有第一次使用引導）
 */
public record OverviewView(BigDecimal netWorth, BigDecimal totalAssets, BigDecimal stockValue, BigDecimal cash,
		BigDecimal totalDebt, BigDecimal weightedRatePercent, BigDecimal leveragePercent, YearMonth month,
		YearMonth previousMonth, YearMonth nextMonth, MonthlyNetWorthChange monthChange,
		BigDecimal stockReturnPercent, AnnualizedReturn stockAnnualized, BigDecimal loanNetGain, AccountMaintenance account, NextPayment nextPayment,
		List<Slice> assetRing, List<Slice> fundingRing, List<Slice> holdingRing, List<ChangeItem> changeItems,
		List<UnfilledPeriod> reminders, List<FlowRow> flows, List<HoldingRow> holdings, LocalDate priceDate,
		List<DueReminder> dueReminders, List<PageNotice> notices) {

	/** 到期前 30 天內或已過期、還沒還清的借款（spec 4.8a-5）。daysToDue 負數＝已過期。 */
	public record DueReminder(String loanName, LocalDate dueDate, int daysToDue, BigDecimal amountAtDue) {

		/** 已經過期幾天（還沒過期是 0），畫面直接顯示。 */
		public int overdueDays() {
			return Math.max(0, -daysToDue);
		}

	}

	/**
	 * 圓環的一段。percent／rest／offset 給 SVG 的 stroke-dasharray、stroke-dashoffset；tone 是 CSS 的顏色名稱
	 * （asset、asset-2、debt-1～4、own、h-1～6）。loan、holding 是這段對應的借款或持股，沒有為 null。
	 */
	public record Slice(String label, BigDecimal amount, BigDecimal percent, BigDecimal rest, BigDecimal offset,
			String tone, LoanCard loan, HoldingRow holding) {
	}

	/** 下一筆還款：哪一筆借款、哪天、多少、從哪個帳戶扣。 */
	public record NextPayment(String loanName, LocalDate date, BigDecimal amount, String accountName) {
	}

	/**
	 * 淨資產變動拆解的一項：名稱與金額（減項是負數）。
	 * inMovements：這一項是一筆一筆的現金異動（配息、利息、存入、支出、餘額調整），可以點到那個月的全部異動逐筆對、
	 * 就地改成實際金額（DR-092 第 2 階段）；股價漲跌、賣出損益不是。
	 */
	public record ChangeItem(String label, BigDecimal amount, boolean inMovements) {
	}

	/** 本月資金移動的一類（例如「買進股票」）與金額合計（正數）。 */
	public record FlowRow(String label, BigDecimal amount) {
	}

}
