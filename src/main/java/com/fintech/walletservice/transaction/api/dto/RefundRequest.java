package com.fintech.walletservice.transaction.api.dto;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;

public record RefundRequest(
		@NotNull(message = "Refund amount is required")
		@DecimalMin(value = "0.01", message = "Refund amount must be at least 0.01")
		@Digits(integer = 15, fraction = 4, message = "Refund amount supports up to 4 decimal places")
		BigDecimal amount,

		@NotBlank(message = "Refund reason is required")
		@Size(max = 255, message = "Reason must be at most 255 characters")
		String reason
) {}