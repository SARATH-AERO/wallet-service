package com.fintech.walletservice.wallet;

import java.math.BigDecimal;

public interface WalletFacade {

	Long createDefaultWallet(Long userId, String currency);

	void lockWalletsInOrder(Long firstWalletId, Long secondWalletId);

	BigDecimal debit(Long walletId, BigDecimal amount);

	BigDecimal credit(Long walletId, BigDecimal amount);

	Long getWalletIdByUserAndCurrency(Long userId, String currency);

	boolean isWalletOwnedByUser(Long walletId, Long userId);

	Long getActiveWalletIdByUserAndCurrency(Long userId, String currency);
}