package com.fintech.walletservice.ledger;

import java.math.BigDecimal;

public interface LedgerFacade {

	/**
	 * Records an immutable, balanced double-entry pair (1 DEBIT + 1 CREDIT)
	 * within the caller's active database transaction.
	 */
	void recordDoubleEntry(
			Long transactionId,
			Long debitWalletId,
			BigDecimal debitBalanceAfter,
			Long creditWalletId,
			BigDecimal creditBalanceAfter,
			BigDecimal amount,
			String currency
	);
}