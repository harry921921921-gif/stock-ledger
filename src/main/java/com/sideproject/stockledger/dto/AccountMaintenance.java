package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.util.List;

import com.sideproject.stockledger.calculator.ChartScaleCalculator.Point;

/**
 * 券商整戶維持率（DR-074）：所有還沒還清、有擔保股票的質押合計。數字都由 LoanService 算好，模板只顯示。
 *
 * @param loanCount         算進來的質押筆數
 * @param collateralValue   擔保市值合計（整數元）
 * @param principal         借款本金合計
 * @param percent           整戶維持率（%，到 0.01）
 * @param level             OK、WARN（低於提醒線）、CALL（低於追繳線）
 * @param warnPercent       提醒線（%）：各筆設定中最高的那個（往保守方向）
 * @param callPercent       追繳線（%）：各筆設定中最高的那個
 * @param topUpPercent      補繳目標（%，DR-084）：各筆設定中最高的那個
 * @param repayToTopUp      追繳估算：還多少本金整戶會回到補繳目標（元，無條件進位；0＝不用補）
 * @param collateralToTopUp 追繳估算：多押多少市值的股票整戶會回到補繳目標（元，無條件進位；0＝不用補）
 * @param dropToWarnPercent 全部一起跌多少 % 會到提醒線；已經低於提醒線為 null
 * @param dropToCallPercent 全部一起跌多少 % 會到追繳線；已經低於追繳線為 null
 * @param markerPercent     維持率條上的位置（刻度 100%～200%，0～100）
 * @param warnLinePercent   提醒線在條上的位置
 * @param callLinePercent   追繳線在條上的位置
 * @param warnZonePercent   追繳線到提醒線那一段（黃色區）的寬度
 * @param needle            半圓儀表的指針端點
 * @param callPoint         半圓儀表上追繳線的位置
 * @param warnPoint         半圓儀表上提醒線的位置
 * @param byStock           以股票看（C3，DR-090）：只有某一檔跌時的跌幅與觸發價，照擔保市值由大到小
 */
public record AccountMaintenance(int loanCount, BigDecimal collateralValue, BigDecimal principal, BigDecimal percent,
		String level, BigDecimal warnPercent, BigDecimal callPercent, BigDecimal topUpPercent, BigDecimal repayToTopUp,
		BigDecimal collateralToTopUp, BigDecimal dropToWarnPercent,
		BigDecimal dropToCallPercent, BigDecimal markerPercent, BigDecimal warnLinePercent,
		BigDecimal callLinePercent, BigDecimal warnZonePercent, Point needle, Point callPoint, Point warnPoint,
		List<StockTrigger> byStock) {
}
