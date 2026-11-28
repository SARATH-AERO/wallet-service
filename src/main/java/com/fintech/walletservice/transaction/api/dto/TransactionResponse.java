package com.fintech.walletservice.transaction.api.dto;

import com.fintech.walletservice.transaction.internal.Transaction;
import com.fintech.walletservice.transaction.internal.TransactionStatus;
import com.fintech.walletservice.transaction.internal.TransactionType;

import java.math.BigDecimal;
import java.time.Instant;

public record TransactionResponse(
		String referenceId,
		TransactionType type,
		TransactionStatus status,
		String externalGatewayRef,
		BigDecimal amount,
		String currency,
		String failureReason,
		Instant createdAt,
		Instant updatedAt
) {
	public static TransactionResponse from(Transaction txn) {
		return new TransactionResponse(
				txn.getReferenceId(),
				txn.getType(),
				txn.getStatus(),
				txn.getExternalGatewayRef(),
				txn.getAmount(),
				txn.getCurrency(),
				txn.getFailureReason(),
				txn.getCreatedAt(),
				txn.getUpdatedAt()
		);
	}
}