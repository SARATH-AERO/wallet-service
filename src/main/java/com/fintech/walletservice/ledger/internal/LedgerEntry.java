package com.fintech.walletservice.ledger.internal;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(
		name = "ledger_entries",
		uniqueConstraints = {
				@UniqueConstraint(
						name = "uk_ledger_txn_wallet_type",
						columnNames = {"transaction_id", "wallet_id", "entry_type"}
				)
		}
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class LedgerEntry {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "transaction_id", nullable = false, updatable = false)
	private Long transactionId;

	@Column(name = "wallet_id", nullable = false, updatable = false)
	private Long walletId;

	@Enumerated(EnumType.STRING)
	@Column(name = "entry_type", nullable = false, updatable = false, length = 30)
	private EntryType entryType;

	@Column(name = "amount", nullable = false, updatable = false, precision = 19, scale = 4)
	private BigDecimal amount;

	@Column(name = "balance_after", nullable = false, updatable = false, precision = 19, scale = 4)
	private BigDecimal balanceAfter;

	@Column(name = "currency", nullable = false, updatable = false, length = 3, columnDefinition = "CHAR(3)")
	private String currency;

	@CreationTimestamp
	@Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
	private Instant createdAt;
}