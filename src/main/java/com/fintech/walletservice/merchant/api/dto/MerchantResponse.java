package com.fintech.walletservice.merchant.api.dto;

import com.fintech.walletservice.merchant.internal.Merchant;
import com.fintech.walletservice.merchant.internal.MerchantStatus;

import java.time.Instant;

public record MerchantResponse(
		Long merchantId,
		Long userId,
		Long walletId,
		String merchantCode,
		String businessName,
		String email,
		MerchantStatus status,
		Instant createdAt
) {
	public static MerchantResponse from(Merchant merchant, Long walletId, String email) {
		return new MerchantResponse(
				merchant.getId(),
				merchant.getUserId(),
				walletId,
				merchant.getMerchantCode(),
				merchant.getBusinessName(),
				email,
				merchant.getStatus(),
				merchant.getCreatedAt()
		);
	}
}