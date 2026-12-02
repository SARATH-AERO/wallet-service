package com.fintech.walletservice.transaction.api.dto;

import jakarta.validation.constraints.Size;

public record ReversalRequest(
		@Size(max = 255, message = "Reason must be at most 255 characters")
		String reason
) {}