package com.fintech.walletservice.merchant.api.dto;

import com.fintech.walletservice.merchant.internal.MerchantStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateMerchantStatusRequest(
		@NotNull(message = "Status is required")
		MerchantStatus status
) {}