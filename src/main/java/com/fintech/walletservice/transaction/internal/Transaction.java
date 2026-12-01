package com.fintech.walletservice.transaction.internal;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(
		name = "transactions",
		uniqueConstraints = {
				@UniqueConstraint(name = "uk_transactions_reference_id", columnNames = "reference_id"),
				@UniqueConstraint(name = "uk_transactions_gateway_ref", columnNames = "external_gateway_ref")
		}
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class Transaction {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "reference_id", nullable = false, updatable = false, length = 64)
	private String referenceId;

	@Enumerated(EnumType.STRING)
	@Column(name = "type", nullable = false, updatable = false, length = 30)
	private TransactionType type;

	@Column(name = "source_wallet_id", nullable = false, updatable = false)
	private Long sourceWalletId;

	@Column(name = "destination_wallet_id", updatable = false)
	private Long destinationWalletId;

	@Column(name = "amount", nullable = false, updatable = false, precision = 19, scale = 4)
	private BigDecimal amount;

	@Column(name = "currency", nullable = false, updatable = false, length = 3, columnDefinition = "CHAR(3)")
	private String currency;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 30)
	@Builder.Default
	private TransactionStatus status = TransactionStatus.INITIATED;

	@Column(name = "external_gateway_ref", length = 128)
	private String externalGatewayRef;

	@Column(name = "failure_reason", columnDefinition = "TEXT")
	private String failureReason;

	@Column(name = "bank_account_ref", updatable = false, length = 100)
	private String bankAccountRef;

	@CreationTimestamp
	@Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
	private Instant createdAt;

	@UpdateTimestamp
	@Column(name = "updated_at", nullable = false, columnDefinition = "TIMESTAMP(6)")
	private Instant updatedAt;

	public void markPending(String externalGatewayRef) {
		this.externalGatewayRef = externalGatewayRef;
		this.status = TransactionStatus.PENDING;
	}

	public void markSuccess() {
		this.status = TransactionStatus.SUCCESS;
		this.failureReason = null;
	}

	public void markFailed(String reason) {
		this.status = TransactionStatus.FAILED;
		this.failureReason = reason;
	}
}