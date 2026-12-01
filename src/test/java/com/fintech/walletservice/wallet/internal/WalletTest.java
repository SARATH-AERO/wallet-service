package com.fintech.walletservice.wallet.internal;

import com.fintech.walletservice.common.exception.InsufficientBalanceException;
import com.fintech.walletservice.common.exception.WalletNotActiveException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class WalletTest {

	private Wallet activeWalletWithBalance(String balance) {
		return Wallet.builder()
				.id(10L)
				.userId(42L)
				.currency("INR")
				.balance(new BigDecimal(balance))
				.blockedAmount(new BigDecimal("0.0000"))
				.status(WalletStatus.ACTIVE)
				.build();
	}

	@Test
	void reserveAndSettle_UpdatesBalancesCorrectly() {
		Wallet wallet = activeWalletWithBalance("5000.0000");

		// Reserve 3000 -> balance=5000, blocked=3000, available=2000
		wallet.reserveFunds(new BigDecimal("3000.0000"));
		assertEquals(0, new BigDecimal("5000.0000").compareTo(wallet.getBalance()));
		assertEquals(0, new BigDecimal("3000.0000").compareTo(wallet.getBlockedAmount()));
		assertEquals(0, new BigDecimal("2000.0000").compareTo(wallet.getAvailableBalance()));

		// Settle 3000 -> balance=2000, blocked=0, available=2000
		BigDecimal balanceAfter = wallet.settleReservedFunds(new BigDecimal("3000.0000"));
		assertEquals(0, new BigDecimal("2000.0000").compareTo(balanceAfter));
		assertEquals(0, new BigDecimal("2000.0000").compareTo(wallet.getBalance()));
		assertEquals(0, BigDecimal.ZERO.compareTo(wallet.getBlockedAmount()));
		assertEquals(0, new BigDecimal("2000.0000").compareTo(wallet.getAvailableBalance()));
	}

	@Test
	void reserveAndRelease_RestoresAvailableBalance() {
		Wallet wallet = activeWalletWithBalance("5000.0000");

		wallet.reserveFunds(new BigDecimal("3000.0000"));
		wallet.releaseReservedFunds(new BigDecimal("3000.0000"));

		// Release 3000 -> balance=5000, blocked=0, available=5000
		assertEquals(0, new BigDecimal("5000.0000").compareTo(wallet.getBalance()));
		assertEquals(0, BigDecimal.ZERO.compareTo(wallet.getBlockedAmount()));
		assertEquals(0, new BigDecimal("5000.0000").compareTo(wallet.getAvailableBalance()));
	}

	@Test
	void reserveFunds_ExceedsAvailableBalance_ThrowsInsufficientBalance() {
		Wallet wallet = activeWalletWithBalance("5000.0000");
		wallet.reserveFunds(new BigDecimal("4000.0000"));

		assertThrows(InsufficientBalanceException.class, () ->
				wallet.reserveFunds(new BigDecimal("2000.0000"))
		);
	}

	@Test
	void reserveFunds_FrozenWallet_ThrowsWalletNotActive() {
		Wallet wallet = Wallet.builder()
				.id(10L)
				.userId(42L)
				.balance(new BigDecimal("5000.0000"))
				.blockedAmount(new BigDecimal("0.0000"))
				.status(WalletStatus.FROZEN)
				.build();

		assertThrows(WalletNotActiveException.class, () ->
				wallet.reserveFunds(new BigDecimal("1000.0000"))
		);
	}
}