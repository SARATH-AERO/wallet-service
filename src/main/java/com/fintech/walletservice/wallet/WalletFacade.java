package com.fintech.walletservice.wallet;

import java.math.BigDecimal;
import java.util.List;

public interface WalletFacade {

	Long createDefaultWallet(Long userId, String currency);

	Long getWalletIdByUserAndCurrency(Long userId, String currency);

	boolean isWalletOwnedByUser(Long walletId, Long userId);

	Long getActiveWalletIdByUserAndCurrency(Long userId, String currency);

	List<Long> getWalletIdsByUserId(Long userId);

	TransferBalanceResult executeAtomicTransfer(
			Long senderUserId,
			Long receiverUserId,
			String currency,
			BigDecimal amount
	);

	record TransferBalanceResult(
			Long senderWalletId,
			BigDecimal senderBalanceAfter,
			Long receiverWalletId,
			BigDecimal receiverBalanceAfter
	) {}

	WalletPairBalanceResult executeAtomicWalletTransferByIds(
			Long sourceWalletId,
			Long destinationWalletId,
			BigDecimal amount
	);

	record WalletPairBalanceResult(
			BigDecimal sourceBalanceAfter,
			BigDecimal destinationBalanceAfter
	) {}

	void reserveFunds(Long walletId, BigDecimal amount);

	BigDecimal settleReservedFunds(Long walletId, BigDecimal amount);

	void releaseReservedFunds(Long walletId, BigDecimal amount);

	WalletPairBalanceResult settleReservedWithdrawal(
			Long userWalletId,
			Long escrowWalletId,
			BigDecimal amount
	);
}