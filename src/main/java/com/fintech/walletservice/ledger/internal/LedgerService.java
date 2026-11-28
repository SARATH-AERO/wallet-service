package com.fintech.walletservice.ledger.internal;

import com.fintech.walletservice.common.util.MoneyUtils;
import com.fintech.walletservice.ledger.LedgerFacade;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

@Service
public class LedgerService implements LedgerFacade {

	private final LedgerRepository ledgerRepository;

	public LedgerService(LedgerRepository ledgerRepository) {
		this.ledgerRepository = ledgerRepository;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void recordDoubleEntry(
			Long transactionId,
			Long debitWalletId,
			BigDecimal debitBalanceAfter,
			Long creditWalletId,
			BigDecimal creditBalanceAfter,
			BigDecimal amount,
			String currency
	) {
		if (debitWalletId.equals(creditWalletId)) {
			throw new IllegalArgumentException("Debit and credit wallets must be distinct");
		}
		if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
			throw new IllegalArgumentException("Ledger amount must be greater than zero");
		}

		BigDecimal scaledAmount = MoneyUtils.requirePositiveScale4(amount, "Ledger amount");
		BigDecimal scaledDebitBalance = MoneyUtils.requireScale4(debitBalanceAfter, "Debit balanceAfter");
		BigDecimal scaledCreditBalance = MoneyUtils.requireScale4(creditBalanceAfter, "Credit balanceAfter");
		String normalizedCurrency = currency.toUpperCase().trim();

		LedgerEntry debitEntry = LedgerEntry.builder()
				.transactionId(transactionId)
				.walletId(debitWalletId)
				.entryType(EntryType.DEBIT)
				.amount(scaledDebitBalance)
				.balanceAfter(debitBalanceAfter.setScale(4, RoundingMode.HALF_EVEN))
				.currency(normalizedCurrency)
				.build();

		LedgerEntry creditEntry = LedgerEntry.builder()
				.transactionId(transactionId)
				.walletId(creditWalletId)
				.entryType(EntryType.CREDIT)
				.amount(scaledCreditBalance)
				.balanceAfter(creditBalanceAfter.setScale(4, RoundingMode.HALF_EVEN))
				.currency(normalizedCurrency)
				.build();

		ledgerRepository.saveAll(List.of(debitEntry, creditEntry));
	}
}