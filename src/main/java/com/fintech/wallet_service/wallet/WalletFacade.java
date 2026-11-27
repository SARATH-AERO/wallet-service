package com.fintech.wallet_service.wallet;

import java.math.BigDecimal;

public interface WalletFacade {

	/**
	 * Provisions a new wallet for a user (called during user registration or multi-currency creation).
	 */
	Long createDefaultWallet(Long userId, String currency);

	/**
	 * Locks two wallets in ascending walletId order (SELECT ... FOR UPDATE) to prevent deadlocks.
	 */
	void lockWalletsInOrder(Long firstWalletId, Long secondWalletId);

	/**
	 * Validates active status + available balance and deducts funds.
	 */
	void debit(Long walletId, BigDecimal amount);

	/**
	 * Validates active status and adds funds.
	 */
	void credit(Long walletId, BigDecimal amount);

	/**
	 * Resolves a user's wallet ID for a given currency.
	 */
	Long getWalletIdByUserAndCurrency(Long userId, String currency);
}
