package com.sideproject.stockledger.dto;

import java.util.List;

/**
 * 引導完成頁的對帳表一列（2026-11-19 審查，DR-057）：使用者拿銀行、券商 App 對照，不對就按連結回那一步改。
 * 文字都由 OnboardingService 組好，模板只顯示。
 *
 * @param group 「帳戶」「借款」「股票」
 * @param item  帳戶名稱、借款名稱或「0050 元大台灣50」
 * @param value 要對照的數字，例如「今天餘額 50,000」「剩餘本金 368,912　下次扣款 2026-11-26」「共 8,000 股（其中質押 6,000 股）」
 * @param links 「去改」的連結（借款質押另有「改擔保」）
 */
public record DoneCheck(String group, String item, String value, List<Link> links) {

	public DoneCheck {
		links = List.copyOf(links);
	}

	public record Link(String label, String url) {
	}

}
