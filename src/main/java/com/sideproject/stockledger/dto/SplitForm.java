package com.sideproject.stockledger.dto;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;

/**
 * 分割／反分割表單（DR-058、DR-105）：哪一天、哪一檔、比例。分割填一股變成幾股（00662 一股拆成五股填 5），
 * 反分割填幾股併成一股（00632R 七股併一股填 7）。
 *
 * @param ratio 分割是一股變成幾股、反分割是幾股併成一股，2～100 的整數
 * @param reverse true 是反分割
 */
public record SplitForm(@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, String stockCode,
		Integer ratio, boolean reverse) {

}
