package com.fintech.wallet_service.wallet.internal;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

@Entity
@Table(
		name = "wallets",
		uniqueConstraints = {
				@UniqueConstraint(name = "uk_wallets_user_currency", columnNames = {"user_id", "currency"})
		}
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Wallet {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private Long userId;

	@Column(name = "currency", nullable = false, length = 3, columnDefinition = "CHAR(3)")
	@Builder.Default
	private String currency = "INR";

	@Column(name = "balance", nullable = false, precision = 19, scale = 4)
	@Builder.Default
	private BigDecimal balance = BigDecimal.ZERO.setScale(4, RoundingMode.UNNECESSARY);

	@Column(name = "blocked_amount", nullable = false, precision = 19, scale = 4)
	@Builder.Default
	private BigDecimal blockedAmount = BigDecimal.ZERO.setScale(4, RoundingMode.UNNECESSARY);

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 30)
	@Builder.Default
	private WalletStatus status = WalletStatus.ACTIVE;

	@Version
	@Column(name = "version", nullable = false)
	@Builder.Default
	private Long version = 0L;

	@CreationTimestamp
	@Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
	private Instant createdAt;

	@UpdateTimestamp
	@Column(name = "updated_at", nullable = false, columnDefinition = "TIMESTAMP(6)")
	private Instant updatedAt;

	@Transient
	public BigDecimal getAvailableBalance() {
		return balance.subtract(blockedAmount);
	}

	@PrePersist
	@PreUpdate
	private void validateFinancialInvariants() {
		if (balance == null || balance.compareTo(BigDecimal.ZERO) < 0) {
			throw new IllegalStateException("Wallet balance cannot be negative");
		}
		if (blockedAmount == null || blockedAmount.compareTo(BigDecimal.ZERO) < 0) {
			throw new IllegalStateException("Wallet blockedAmount cannot be negative");
		}
		if (balance.compareTo(blockedAmount) < 0) {
			throw new IllegalStateException("Wallet balance cannot be less than blockedAmount");
		}
	}
}
