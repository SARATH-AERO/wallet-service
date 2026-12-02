package com.fintech.walletservice.transaction.api.dto;

import com.fintech.walletservice.transaction.internal.Transaction;
import com.fintech.walletservice.transaction.internal.TransactionStatus;
import com.fintech.walletservice.transaction.internal.TransactionType;

import java.math.BigDecimal;
import java.time.Instant;

public record TransactionResponse(
		String referenceId,
		Long parentTransactionId,
		String merchantCode,
		TransactionType type,
		TransactionStatus status,
		String externalGatewayRef,
		String maskedBankAccountRef,
		BigDecimal amount,
		BigDecimal refundedAmount,
		String currency,
		String failureReason,
		Instant createdAt,
		Instant updatedAt
) {
	public static TransactionResponse from(Transaction txn) {
		return new TransactionResponse(
				txn.getReferenceId(),
				txn.getParentTransactionId(),
				txn.getMerchantCode(),
				txn.getType(),
				txn.getStatus(),
				txn.getExternalGatewayRef(),
				maskAccountRef(txn.getBankAccountRef()),
				txn.getAmount(),
				txn.getRefundedAmount(),
				txn.getCurrency(),
				txn.getFailureReason(),
				txn.getCreatedAt(),
				txn.getUpdatedAt()
		);
	}

	private static String maskAccountRef(String ref) {
		if (ref == null || ref.isBlank()) {
			return null;
		}
		if (ref.length() <= 4) {
			return "****";
		}
		return "*".repeat(ref.length() - 4) + ref.substring(ref.length() - 4);
	}
}