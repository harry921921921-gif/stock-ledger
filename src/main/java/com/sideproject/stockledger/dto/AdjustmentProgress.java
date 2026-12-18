package com.sideproject.stockledger.dto;

/**
 * 報酬計算機的歷史資料準備進度（spec 5.7、7.1-8，DR-102）。
 *
 * @param ready 每個來源都抓到最近一週內，可以從股票帶入
 * @param running 背景正在抓
 * @param doneYears 除權息表（一年一年抓的兩張）已完成的年數
 * @param totalYears 除權息表要抓的總年數（上市從 2003、上櫃從 2007 到今年）
 */
public record AdjustmentProgress(boolean ready, boolean running, int doneYears, int totalYears) {
}
