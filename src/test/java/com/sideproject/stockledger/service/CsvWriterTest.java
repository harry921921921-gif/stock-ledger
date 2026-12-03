package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/** 匯出用的 CSV（DR-067）：RFC 4180 的跳脫、資料庫型別的寫法、Excel 公式注入的防護。純 Java，不用 Spring。 */
class CsvWriterTest {

	@Test
	void plainValuesJoinedWithCommaAndCrLf() {
		assertThat(CsvWriter.row(List.of("id", "name"))).isEqualTo("id,name\r\n");
		assertThat(CsvWriter.row(Arrays.asList(1L, "玉山交割戶", null))).isEqualTo("1,玉山交割戶,\r\n");
	}

	/** 有逗號、雙引號、換行的用雙引號包起來，裡面的雙引號變兩個。 */
	@Test
	void quotesWhenNeeded() {
		assertThat(CsvWriter.cell("a,b")).isEqualTo("\"a,b\"");
		assertThat(CsvWriter.cell("說 \"好\"")).isEqualTo("\"說 \"\"好\"\"\"");
		assertThat(CsvWriter.cell("兩\n行")).isEqualTo("\"兩\n行\"");
		assertThat(CsvWriter.cell("x\r")).isEqualTo("\"x\r\"");
	}

	/** 金額不用科學記號、不加千分位；日期 ISO；日期時間到秒，中間空白（Excel 認得）；布林 true／false。 */
	@Test
	void databaseTypes() {
		assertThat(CsvWriter.cell(new BigDecimal("1E+3"))).isEqualTo("1000");
		assertThat(CsvWriter.cell(new BigDecimal("5133.0000"))).isEqualTo("5133.0000");
		assertThat(CsvWriter.cell(new BigDecimal("-4466"))).isEqualTo("-4466");
		assertThat(CsvWriter.cell(LocalDate.of(2026, 11, 21))).isEqualTo("2026-11-21");
		assertThat(CsvWriter.cell(Date.valueOf(LocalDate.of(2026, 11, 21)))).isEqualTo("2026-11-21");
		assertThat(CsvWriter.cell(LocalDateTime.of(2026, 11, 21, 14, 5))).isEqualTo("2026-11-21 14:05:00");
		assertThat(CsvWriter.cell(Timestamp.valueOf(LocalDateTime.of(2026, 11, 21, 14, 5, 9))))
			.isEqualTo("2026-11-21 14:05:09");
		assertThat(CsvWriter.cell(Boolean.TRUE)).isEqualTo("true");
	}

	/**
	 * 文字開頭是 = + - @ 或 Tab、CR 的，前面加一個單引號，Excel 打開時才不會當成公式執行（CSV 注入）。
	 * 只有文字欄位會這樣；數字欄位（負數金額）不受影響。
	 */
	@Test
	void formulaLikeTextIsNeutralized() {
		assertThat(CsvWriter.cell("=1+1")).isEqualTo("'=1+1");
		assertThat(CsvWriter.cell("+886")).isEqualTo("'+886");
		assertThat(CsvWriter.cell("-x")).isEqualTo("'-x");
		assertThat(CsvWriter.cell("@SUM(A1)")).isEqualTo("'@SUM(A1)");
		assertThat(CsvWriter.cell("\t1")).isEqualTo("'\t1");
		assertThat(CsvWriter.cell("=a,b")).isEqualTo("\"'=a,b\"");
		assertThat(CsvWriter.cell("土銀")).isEqualTo("土銀");
	}

	@Test
	void fileStartsWithBomForExcel() {
		assertThat(CsvWriter.BOM).isEqualTo("﻿");
	}

}
