package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 圖表的長度與位置（設計文件 2026-11-26-terminal-style 第 5 節）：Service 用這裡算好，模板只把數字放進 style。
 * 純 Java、不依賴 Spring。全部到 0.01、HALF_UP。
 */
public final class ChartScaleCalculator {

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private static final BigDecimal TRACK_MIN = BigDecimal.valueOf(100);

	private static final BigDecimal TRACK_RANGE = BigDecimal.valueOf(100);

	private ChartScaleCalculator() {
	}

	/** 圓環的一段：占多少 %、剩下多少 %（100 − percent）、從哪裡開始（前面各段加總 %）。 */
	public record Segment(BigDecimal percent, BigDecimal rest, BigDecimal offset) {
	}

	/** 維持率條：刻度 100%～200%，回傳在條上的位置 0～100（%）；超出刻度停在兩端。 */
	public static BigDecimal trackPercent(BigDecimal ratioPercent) {
		BigDecimal position = ratioPercent.subtract(TRACK_MIN)
			.multiply(HUNDRED)
			.divide(TRACK_RANGE, 2, RoundingMode.HALF_UP);
		return position.max(BigDecimal.ZERO).min(HUNDRED);
	}

	/** SVG 上的一個點（到 0.01）。 */
	public record Point(BigDecimal x, BigDecimal y) {
	}

	/** 半圓儀表（viewBox 0 0 220 124）：圓心 (110, 112)、半徑 90。 */
	public static final int GAUGE_CX = 110;

	public static final int GAUGE_CY = 112;

	public static final int GAUGE_R = 90;

	/**
	 * 半圓儀表上的點：trackPercent 0 在最左、100 在最右（角度 180° × (1 − p ÷ 100)）。
	 * 這是畫圖用的座標，不是金額，所以三角函數用 double，結果再轉成 BigDecimal 到 0.01。
	 */
	public static Point gaugePoint(BigDecimal trackPercent) {
		double p = trackPercent.max(BigDecimal.ZERO).min(HUNDRED).doubleValue();
		double angle = Math.toRadians(180 * (1 - p / 100));
		return new Point(BigDecimal.valueOf(GAUGE_CX + GAUGE_R * Math.cos(angle)).setScale(2, RoundingMode.HALF_UP),
				BigDecimal.valueOf(GAUGE_CY - GAUGE_R * Math.sin(angle)).setScale(2, RoundingMode.HALF_UP));
	}

	/** 漲跌條的長度：|值| ÷ 最大那一項的 |值| × 100；最大是 0 時全部是 0。 */
	public static List<BigDecimal> bars(List<BigDecimal> values) {
		BigDecimal max = values.stream().map(BigDecimal::abs).reduce(BigDecimal.ZERO, BigDecimal::max);
		return values.stream()
			.map(v -> max.signum() == 0 ? BigDecimal.ZERO
					: v.abs().multiply(HUNDRED).divide(max, 2, RoundingMode.HALF_UP))
			.toList();
	}

	/** 圓環：每個值占總和的比例。負數當成 0；總和是 0 時每段都是 0。 */
	public static List<Segment> ring(List<BigDecimal> values) {
		BigDecimal total = values.stream().map(v -> v.max(BigDecimal.ZERO)).reduce(BigDecimal.ZERO, BigDecimal::add);
		List<Segment> segments = new ArrayList<>();
		BigDecimal offset = BigDecimal.ZERO;
		for (BigDecimal value : values) {
			BigDecimal percent = total.signum() == 0 ? BigDecimal.ZERO
					: value.max(BigDecimal.ZERO).multiply(HUNDRED).divide(total, 2, RoundingMode.HALF_UP);
			segments.add(new Segment(percent, HUNDRED.subtract(percent), offset));
			offset = offset.add(percent);
		}
		return segments;
	}

}
