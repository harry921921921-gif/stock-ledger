package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 一筆歷史價格調整事件（除權息、分割、反分割、面額變更、減資；spec 5.7）：事件前一天收盤價與恢復買賣參考價。
 * 含息總報酬乘上「前收盤 ÷ 參考價」，配息再投入、配股、分割、減資都用這一條。
 */
public record PriceAdjustment(LocalDate date, BigDecimal preClose, BigDecimal refPrice) {
}
