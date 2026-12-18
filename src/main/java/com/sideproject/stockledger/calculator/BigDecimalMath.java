package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * BigDecimal 的 ln、exp 與小數次方（DR-101，從 XirrCalculator 搬出來共用）。純 Java、不依賴 Spring。
 *
 * <p>規定不用 double，所以小數次方用 x^y ＝ exp(y × ln x)，ln 與 exp 用級數自己算。
 */
public final class BigDecimalMath {

	/** 中間值的精度：34 位有效數字（IEEE decimal128），HALF_UP。 */
	public static final MathContext MC = new MathContext(34, RoundingMode.HALF_UP);

	/** 級數加到某一項小於這個值就停。 */
	private static final BigDecimal EPSILON = new BigDecimal("1E-40");

	private static final BigDecimal TWO = BigDecimal.valueOf(2);

	private static final BigDecimal HALF = new BigDecimal("0.5");

	private static final BigDecimal LN2 = lnNear1(TWO);

	private BigDecimalMath() {
	}

	/** base 的 exponent 次方（base > 0）：exp(exponent × ln base)。 */
	public static BigDecimal pow(BigDecimal base, BigDecimal exponent) {
		return exp(exponent.multiply(ln(base), MC));
	}

	/** 自然對數（x > 0）：先乘除 2 把 x 拉到 0.5～2 之間，再用 atanh 級數。 */
	public static BigDecimal ln(BigDecimal x) {
		if (x.signum() <= 0) {
			throw new IllegalArgumentException("ln 只接受正數");
		}
		int k = 0;
		BigDecimal m = x;
		while (m.compareTo(TWO) > 0) {
			m = m.divide(TWO, MC);
			k++;
		}
		while (m.compareTo(HALF) < 0) {
			m = m.multiply(TWO, MC);
			k--;
		}
		return lnNear1(m).add(LN2.multiply(BigDecimal.valueOf(k), MC), MC);
	}

	/** ln(m) ＝ 2 × Σ z^(2n+1) ÷ (2n+1)，z ＝ (m − 1) ÷ (m + 1)；m 在 0.5～2 之間收斂很快。 */
	private static BigDecimal lnNear1(BigDecimal m) {
		BigDecimal z = m.subtract(BigDecimal.ONE).divide(m.add(BigDecimal.ONE), MC);
		BigDecimal z2 = z.multiply(z, MC);
		BigDecimal power = z;
		BigDecimal sum = BigDecimal.ZERO;
		for (int n = 1;; n += 2) {
			BigDecimal term = power.divide(BigDecimal.valueOf(n), MC);
			sum = sum.add(term, MC);
			if (term.abs().compareTo(EPSILON) < 0) {
				break;
			}
			power = power.multiply(z2, MC);
		}
		return sum.multiply(TWO, MC);
	}

	/** e^y：先把 y 折半到絕對值 ≤ 0.5，泰勒級數算完再平方回來。 */
	public static BigDecimal exp(BigDecimal y) {
		int halvings = 0;
		BigDecimal v = y;
		while (v.abs().compareTo(HALF) > 0) {
			v = v.divide(TWO, MC);
			halvings++;
		}
		BigDecimal sum = BigDecimal.ONE;
		BigDecimal term = BigDecimal.ONE;
		for (int n = 1;; n++) {
			term = term.multiply(v, MC).divide(BigDecimal.valueOf(n), MC);
			sum = sum.add(term, MC);
			if (term.abs().compareTo(EPSILON) < 0) {
				break;
			}
		}
		for (int i = 0; i < halvings; i++) {
			sum = sum.multiply(sum, MC);
		}
		return sum;
	}

}
