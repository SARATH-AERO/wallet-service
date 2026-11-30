package com.fintech.walletservice.transaction.api.dto;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;

public record TransferRequest(
		@NotBlank(message = "Receiver email is required")
		@Email(message = "Invalid receiver email")
		String receiverEmail,

		@NotNull(message = "Amount is required")
		@DecimalMin(value = "0.01", message = "Amount must be at least 0.01")
		@Digits(integer = 15, fraction = 4, message = "Amount supports up to 4 decimal places")
		BigDecimal amount,

		@Pattern(regexp = "^[A-Z]{3}$", message = "Currency must be a 3-letter ISO code")
		String currency
) {}