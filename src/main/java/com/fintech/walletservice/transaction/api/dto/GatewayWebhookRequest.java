package com.fintech.walletservice.transaction.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record GatewayWebhookRequest(
		@NotBlank(message = "externalGatewayRef is required")
		String externalGatewayRef,

		@NotBlank(message = "status is required")
		@Pattern(regexp = "^(SUCCESS|FAILED)$", message = "Status must be SUCCESS or FAILED")
		String status,

		String failureReason
) {}



