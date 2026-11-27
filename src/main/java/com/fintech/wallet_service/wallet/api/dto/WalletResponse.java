package com.fintech.wallet_service.wallet.api.dto;

import com.fintech.wallet_service.wallet.internal.Wallet;
import com.fintech.wallet_service.wallet.internal.WalletStatus;

import java.math.BigDecimal;
import java.time.Instant;

public record WalletResponse(
		Long walletId,
		Long userId,
		String currency,
		BigDecimal balance,
		BigDecimal blockedAmount,
		BigDecimal availableBalance,
		WalletStatus status,
		Instant createdAt,
		Instant updatedAt
) {
	public static WalletResponse from(Wallet wallet) {
		return new WalletResponse(
				wallet.getId(),
				wallet.getUserId(),
				wallet.getCurrency(),
				wallet.getBalance(),
				wallet.getBlockedAmount(),
				wallet.getAvailableBalance(),
				wallet.getStatus(),
				wallet.getCreatedAt(),
				wallet.getUpdatedAt()
		);
	}
}
