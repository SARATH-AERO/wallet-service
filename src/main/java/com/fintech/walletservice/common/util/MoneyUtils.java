package com.fintech.walletservice.common.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class MoneyUtils {

	public static final int SCALE = 4;

	private MoneyUtils() {}

	/**
	 * Validates that a monetary amount is non-null, strictly positive, and has at most 4 decimal places.
	 */
	public static BigDecimal requirePositiveScale4(BigDecimal amount, String fieldName) {
		BigDecimal scaled = requireScale4(amount, fieldName);
		if (scaled.compareTo(BigDecimal.ZERO) <= 0) {
			throw new IllegalArgumentException(fieldName + " must be greater than zero");
		}
		return scaled;
	}

	/**
	 * Validates that a monetary value (such as balanceAfter, which can be 0) has at most 4 decimal places.
	 */
	public static BigDecimal requireScale4(BigDecimal value, String fieldName) {
		if (value == null) {
			throw new IllegalArgumentException(fieldName + " must not be null");
		}
		if (value.stripTrailingZeros().scale() > SCALE) {
			throw new IllegalArgumentException(fieldName + " supports at most " + SCALE + " decimal places");
		}
		return value.setScale(SCALE, RoundingMode.UNNECESSARY);
	}
}