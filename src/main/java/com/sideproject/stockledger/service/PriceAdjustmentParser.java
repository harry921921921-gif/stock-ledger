package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import com.sideproject.stockledger.entity.AdjustmentKind;
import com.sideproject.stockledger.entity.AdjustmentSource;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 報酬計算機的官方參考價表解析（spec 5.7，DR-101）：七張表都讀成「代號、日期、種類、前收盤、參考價」。
 *
 * <p>欄位照名稱找（證交所除權息表 2005 年和 2010 年以後的欄位不一樣），找不到就丟例外，不會讀錯欄。
 * 前收盤或參考價是「--」或不是正數的列略過：乘進去的「前收盤 ÷ 參考價」不能用猜的。
 */
final class PriceAdjustmentParser {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private PriceAdjustmentParser() {
	}

	record Row(String code, LocalDate date, AdjustmentKind kind, BigDecimal preClose, BigDecimal refPrice) {
	}

	/** 每張表的欄位名稱；kindColumn 只有證交所 ETF 分割表有（「分割」或「反分割」）。 */
	private record Layout(String date, String code, String preClose, String refPrice, AdjustmentKind kind,
			String kindColumn) {
	}

	static List<Row> parse(AdjustmentSource source, String json) {
		Layout layout = layout(source);
		JsonNode root = readObject(json);
		JsonNode table = source.name().startsWith("TPEX") ? tpexTable(root) : twseTable(root);
		List<Row> result = new ArrayList<>();
		JsonNode data = table == null ? null : table.get("data");
		if (data == null || !data.isArray() || data.isEmpty()) {
			return result;
		}
		List<String> fields = new ArrayList<>();
		JsonNode fieldNodes = table.get("fields");
		if (fieldNodes != null && fieldNodes.isArray()) {
			fieldNodes.forEach(f -> fields.add(f.asString().strip()));
		}
		int date = column(fields, layout.date());
		int code = column(fields, layout.code());
		int pre = column(fields, layout.preClose());
		int ref = column(fields, layout.refPrice());
		int kindColumn = layout.kindColumn() == null ? -1 : column(fields, layout.kindColumn());
		for (JsonNode row : data) {
			if (!row.isArray() || row.size() < fields.size()) {
				continue;
			}
			BigDecimal preClose = TwseParser.number(row.get(pre).asString());
			BigDecimal refPrice = TwseParser.number(row.get(ref).asString());
			if (preClose == null || refPrice == null || preClose.signum() <= 0 || refPrice.signum() <= 0) {
				continue;
			}
			AdjustmentKind kind = layout.kind();
			if (kindColumn >= 0) {
				kind = "反分割".equals(row.get(kindColumn).asString().strip()) ? AdjustmentKind.REVERSE_SPLIT
						: AdjustmentKind.SPLIT;
			}
			else if (source == AdjustmentSource.TPEX_ETF_SPLIT) {
				kind = preClose.compareTo(refPrice) > 0 ? AdjustmentKind.SPLIT : AdjustmentKind.REVERSE_SPLIT;
			}
			result.add(new Row(row.get(code).asString().strip(), TwseParser.anyDate(row.get(date).asString()), kind,
					preClose, refPrice));
		}
		return result;
	}

	private static Layout layout(AdjustmentSource source) {
		return switch (source) {
			case TWSE_EX_RIGHT -> new Layout("資料日期", "股票代號", "除權息前收盤價", "除權息參考價", AdjustmentKind.EX_RIGHT, null);
			case TPEX_EX_RIGHT -> new Layout("除權息日期", "代號", "除權息前收盤價", "除權息參考價", AdjustmentKind.EX_RIGHT, null);
			case TWSE_ETF_SPLIT -> new Layout("恢復買賣日期", "ETF代號", "停止買賣前收盤價格", "恢復買賣參考價", AdjustmentKind.SPLIT,
					"分割(反分割)");
			case TPEX_ETF_SPLIT -> new Layout("恢復買賣日期", "證券代號", "最後交易日之收盤價格", "恢復買賣開始參考價",
					AdjustmentKind.SPLIT, null);
			case TWSE_PAR -> new Layout("恢復買賣日期", "股票代號", "停止買賣前收盤價格", "恢復買賣參考價", AdjustmentKind.PAR_CHANGE,
					null);
			case TWSE_REDUCTION -> new Layout("恢復買賣日期", "股票代號", "停止買賣前收盤價格", "恢復買賣參考價",
					AdjustmentKind.REDUCTION, null);
			case TPEX_REDUCTION -> new Layout("恢復買賣日期", "股票代號", "最後交易日之收盤價格", "減資恢復買賣開始日參考價格",
					AdjustmentKind.REDUCTION, null);
		};
	}

	private static int column(List<String> fields, String name) {
		int index = fields.indexOf(name);
		if (index < 0) {
			throw new IllegalArgumentException("官方表找不到欄位「" + name + "」：" + fields);
		}
		return index;
	}

	/** 證交所：stat 不是 OK（例如查詢日期太早）丟例外；資料在最外層。 */
	private static JsonNode twseTable(JsonNode root) {
		if (!"OK".equals(text(root, "stat"))) {
			throw new IllegalArgumentException("證交所沒有回傳資料：" + text(root, "stat"));
		}
		return root;
	}

	/** 櫃買：沒有 tables 或 stat 不是 ok 丟例外；資料在 tables[0]，tables 是空的代表沒有資料。 */
	private static JsonNode tpexTable(JsonNode root) {
		String stat = text(root, "stat");
		JsonNode tables = root.get("tables");
		if (tables == null || !tables.isArray() || (stat != null && !"ok".equalsIgnoreCase(stat))) {
			throw new IllegalArgumentException("櫃買中心沒有回傳資料：" + stat);
		}
		return tables.isEmpty() ? null : tables.get(0);
	}

	private static JsonNode readObject(String json) {
		JsonNode root;
		try {
			root = JSON.readTree(json);
		}
		catch (JacksonException ex) {
			throw new IllegalArgumentException("回應不是 JSON", ex);
		}
		if (root == null || !root.isObject()) {
			throw new IllegalArgumentException("回應不是物件");
		}
		return root;
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return value == null || value.isNull() ? null : value.asString();
	}

}
