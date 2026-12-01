package com.fintech.walletservice.transaction.api.dto;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;

public record WithdrawalRequest(
		@NotNull(message = "Amount is required")
		@DecimalMin(value = "0.01", message = "Amount must be at least 0.01")
		@Digits(integer = 15, fraction = 4, message = "Amount supports up to 4 decimal places")
		BigDecimal amount,

		@Pattern(regexp = "^[A-Z]{3}$", message = "Currency must be a 3-letter ISO code")
		String currency,

		@NotBlank(message = "Bank account reference is required")
		@Size(max = 100, message = "Bank account reference must be at most 100 characters")
		String bankAccountRef
) {}