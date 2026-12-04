package com.fintech.walletservice.wallet.internal;

public record WalletBalanceChangedEvent(
		Long userId,
		String currency
) {}