package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sideproject.stockledger.entity.AdjustmentKind;
import com.sideproject.stockledger.entity.AdjustmentSource;
import com.sideproject.stockledger.service.PriceAdjustmentParser.Row;

/**
 * 報酬計算機的官方參考價表解析（spec 5.7，DR-101）。
 * fixture 是 2026-12-18 查證時的真實回應節錄（櫃買 ETF 分割表一直 0 筆，格式照 DR-072 既有的解析）。
 */
class PriceAdjustmentParserTest {

	/** 證交所 TWT49U，2005 年的表頭（有「權值」「息值」兩欄）。 */
	static final String TWSE_EX_RIGHT_2005 = """
			{"stat":"OK","fields":["資料日期","股票代號","股票名稱","除權息前收盤價","除權息參考價","權值","息值","權值+息值","權/息","漲停價格","跌停價格","開盤競價基準","減除股利參考價","詳細資料","最近一次申報資料 季別/日期","最近一次申報每股 (單位)淨值","最近一次申報每股 (單位)盈餘"],
			"data":[["94年01月11日","6280","崇貿","33.00","27.48",5.52,0,"5.520000","權","29.40","25.60","27.50","27.48","6280,20050111","","",""]]}
			""";

	/** 證交所 TWT49U，2010 年以後的表頭（只有「權值+息值」）。 */
	static final String TWSE_EX_RIGHT_2015 = """
			{"stat":"OK","fields":["資料日期","股票代號","股票名稱","除權息前收盤價","除權息參考價","權值+息值","權/息","漲停價格","跌停價格","開盤競價基準","減除股利參考價","詳細資料","最近一次申報資料 季別/日期","最近一次申報每股 (單位)淨值","最近一次申報每股 (單位)盈餘"],
			"data":[["104年01月05日","2353","宏碁","21.35","21.02","0.325605","權","22.80","19.55","21.35","21.35","2353,20150105","","",""]]}
			""";

	static final String TPEX_EX_RIGHT = """
			{"tables":[{"fields":["除權息日期","代號","名稱","除權息前收盤價","除權息參考價","權值","息值","權值+息值","權/息","漲停價","跌停價","開始交易基準價","減除股利參考價","現金股利","每仟股無償配股","現金增資股數","現金增資認購價","公開承銷股數","員工認購股數","原股東認購股數","按持股比例仟股認購"],
			"data":[["105/07/01","3211","順達","47.50","44.00","0.00","3.50000000","3.50","除息","48.40","39.60","44.00","44.00","3.50000000","0.00000000","0","0.00","0","0","0","0.00000000"],
			["105/07/01","5364","力麗店","27.50","24.66","1.84","1.00000000","2.84","除權息","29.15","22.20","26.50","26.50","1.00000000","0.00000000","4000000","20.00","400000","400000","3200000","316.83356535"]]}],"stat":"ok"}
			""";

	static final String TWSE_ETF_SPLIT = """
			{"stat":"OK","fields":["恢復買賣日期","ETF代號","名稱","分割(反分割)","停止買賣前收盤價格","恢復買賣參考價","漲停價格","跌停價格","開盤競價基準"],
			"data":[["114/02/19","00676R","富邦臺灣加權反1","反分割","2.04","12.23","13.45","11.01","12.23"],
			["114/06/18","0050","元大台灣50","分割","188.65","47.16","51.85","42.45","47.15"]]}
			""";

	static final String TPEX_ETF_SPLIT = """
			{"tables":[{"fields":["恢復買賣日期","證券代號","證券名稱","最後交易日之收盤價格","恢復買賣開始參考價","漲停價格","跌停價格","開始交易基準價","詳細資料"],
			"data":[["113/12/11","00888R","假的上櫃反1","3.28","22.96","25.25","20.67","22.96",""]]}],"stat":"ok"}
			""";

	/** 證交所 TWTB8U 變更面額恢復買賣參考價（千分位要去掉）。 */
	static final String TWSE_PAR = """
			{"stat":"OK","fields":["恢復買賣日期","股票代號","名稱","停止買賣前收盤價格","恢復買賣參考價","漲停價格","跌停價格","開盤競價基準","詳細資料"],
			"data":[["115/01/19","7780","大研生醫","185.00","18.50","20.35","16.65","18.50","7780,20260109,20260119"],
			["115/09/07","6949","沛爾生醫-創","1,490.00","74.50","81.90","67.10","74.50","6949,20260827,20260907"]]}
			""";

	static final String TWSE_REDUCTION = """
			{"stat":"OK","fields":["恢復買賣日期","股票代號","名稱","停止買賣前收盤價格","恢復買賣參考價","漲停價格","跌停價格","開盤競價基準","除權參考價","減資原因","詳細資料"],
			"data":[["105/01/05","2387","精元","14.85","15.62","17.15","14.10","15.60","--","退還股款","2387  ,20151222"]]}
			""";

	/** 櫃買 revivt：日期是沒有斜線的 1050108。 */
	static final String TPEX_REDUCTION = """
			{"date":"20160101~20261218","tables":[{"fields":["恢復買賣日期","股票代號","名稱","最後交易日之收盤價格","減資恢復買賣開始日參考價格","漲停價格","跌停價格","開始交易基準價","除權參考價","減資原因","詳細資料"],
			"data":[["1050108","3623","富晶通","43.80","66.00","72.60","59.40","66.00","0.00","現金減資",""]]}],"stat":"ok"}
			""";

	private static void assertRow(Row row, String code, String date, AdjustmentKind kind, String preClose, String refPrice) {
		assertThat(row.code()).isEqualTo(code);
		assertThat(row.date()).isEqualTo(LocalDate.parse(date));
		assertThat(row.kind()).isEqualTo(kind);
		assertThat(row.preClose()).isEqualByComparingTo(preClose);
		assertThat(row.refPrice()).isEqualByComparingTo(refPrice);
	}

	@Test
	void twseExRight_2005Fields() {
		List<Row> rows = PriceAdjustmentParser.parse(AdjustmentSource.TWSE_EX_RIGHT, TWSE_EX_RIGHT_2005);
		assertThat(rows).hasSize(1);
		assertRow(rows.get(0), "6280", "2005-01-11", AdjustmentKind.EX_RIGHT, "33.00", "27.48");
	}

	@Test
	void twseExRight_2015Fields() {
		List<Row> rows = PriceAdjustmentParser.parse(AdjustmentSource.TWSE_EX_RIGHT, TWSE_EX_RIGHT_2015);
		assertThat(rows).hasSize(1);
		assertRow(rows.get(0), "2353", "2015-01-05", AdjustmentKind.EX_RIGHT, "21.35", "21.02");
	}

	@Test
	void tpexExRight_rows() {
		List<Row> rows = PriceAdjustmentParser.parse(AdjustmentSource.TPEX_EX_RIGHT, TPEX_EX_RIGHT);
		assertThat(rows).hasSize(2);
		assertRow(rows.get(0), "3211", "2016-07-01", AdjustmentKind.EX_RIGHT, "47.50", "44.00");
		assertRow(rows.get(1), "5364", "2016-07-01", AdjustmentKind.EX_RIGHT, "27.50", "24.66");
	}

	@Test
	void twseEtfSplit_0050() {
		List<Row> rows = PriceAdjustmentParser.parse(AdjustmentSource.TWSE_ETF_SPLIT, TWSE_ETF_SPLIT);
		assertThat(rows).hasSize(2);
		assertRow(rows.get(0), "00676R", "2025-02-19", AdjustmentKind.REVERSE_SPLIT, "2.04", "12.23");
		assertRow(rows.get(1), "0050", "2025-06-18", AdjustmentKind.SPLIT, "188.65", "47.16");
	}

	/** 櫃買的表沒有「分割(反分割)」欄：前收盤比參考價小是反分割。 */
	@Test
	void tpexEtfSplit_reverse() {
		List<Row> rows = PriceAdjustmentParser.parse(AdjustmentSource.TPEX_ETF_SPLIT, TPEX_ETF_SPLIT);
		assertThat(rows).hasSize(1);
		assertRow(rows.get(0), "00888R", "2024-12-11", AdjustmentKind.REVERSE_SPLIT, "3.28", "22.96");
	}

	@Test
	void twsePar_row() {
		List<Row> rows = PriceAdjustmentParser.parse(AdjustmentSource.TWSE_PAR, TWSE_PAR);
		assertThat(rows).hasSize(2);
		assertRow(rows.get(0), "7780", "2026-01-19", AdjustmentKind.PAR_CHANGE, "185.00", "18.50");
		assertRow(rows.get(1), "6949", "2026-09-07", AdjustmentKind.PAR_CHANGE, "1490.00", "74.50");
	}

	@Test
	void twseReduction_row() {
		List<Row> rows = PriceAdjustmentParser.parse(AdjustmentSource.TWSE_REDUCTION, TWSE_REDUCTION);
		assertThat(rows).hasSize(1);
		assertRow(rows.get(0), "2387", "2016-01-05", AdjustmentKind.REDUCTION, "14.85", "15.62");
	}

	@Test
	void tpexReduction_compactDate() {
		List<Row> rows = PriceAdjustmentParser.parse(AdjustmentSource.TPEX_REDUCTION, TPEX_REDUCTION);
		assertThat(rows).hasSize(1);
		assertRow(rows.get(0), "3623", "2016-01-08", AdjustmentKind.REDUCTION, "43.80", "66.00");
	}

	/** 參考價是「--」或 0 的列略過，不能當成 1 乘進去。 */
	@Test
	void parse_skipsDashAndZero() {
		String json = """
				{"stat":"OK","fields":["恢復買賣日期","股票代號","名稱","停止買賣前收盤價格","恢復買賣參考價"],
				"data":[["105/01/05","2387","精元","14.85","--"],["105/02/02","1456","怡華","4.41","0.00"],
				["105/03/03","1101","台泥","0.00","10.00"],["105/04/01","2330","台積電","100.00","90.00"]]}
				""";
		List<Row> rows = PriceAdjustmentParser.parse(AdjustmentSource.TWSE_REDUCTION, json);
		assertThat(rows).extracting(Row::code).containsExactly("2330");
	}

	@Test
	void parse_wrongStatThrows() {
		assertThatThrownBy(() -> PriceAdjustmentParser.parse(AdjustmentSource.TWSE_REDUCTION,
				"{\"stat\":\"查詢開始日期小於100年1月1日，請重新查詢!\"}"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void parse_tpexWithoutTablesThrows() {
		assertThatThrownBy(() -> PriceAdjustmentParser.parse(AdjustmentSource.TPEX_REDUCTION, "{\"stat\":\"ok\"}"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	/** 欄位名稱對不上（官方改版）要丟例外，不能讀錯欄。 */
	@Test
	void parse_missingFieldThrows() {
		String json = """
				{"stat":"OK","fields":["恢復買賣日期","股票代號","名稱","收盤價","參考價"],
				"data":[["105/01/05","2387","精元","14.85","15.62"]]}
				""";
		assertThatThrownBy(() -> PriceAdjustmentParser.parse(AdjustmentSource.TWSE_REDUCTION, json))
			.isInstanceOf(IllegalArgumentException.class);
	}

	/** 沒有資料的年份回空，不用檢查表頭。 */
	@Test
	void parse_emptyDataIsEmpty() {
		assertThat(PriceAdjustmentParser.parse(AdjustmentSource.TWSE_ETF_SPLIT, "{\"stat\":\"OK\",\"data\":[]}")).isEmpty();
		assertThat(PriceAdjustmentParser.parse(AdjustmentSource.TPEX_EX_RIGHT, "{\"tables\":[],\"stat\":\"ok\"}")).isEmpty();
	}

}
