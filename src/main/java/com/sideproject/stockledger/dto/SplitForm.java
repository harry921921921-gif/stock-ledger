package com.sideproject.stockledger.dto;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;

/**
 * 股票分割表單（DR-058）：哪一天、哪一檔、一股變成幾股（例如 00662 2026-11-17 一股拆成五股填 5）。
 *
 * @param ratio 一股變成幾股，2～100 的整數
 */
public record SplitForm(@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, String stockCode,
		Integer ratio) {

}
