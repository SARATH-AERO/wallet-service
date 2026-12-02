package com.fintech.walletservice.merchant.internal;

import com.fintech.walletservice.common.exception.InvalidMerchantStateException;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

@Entity
@Table(
		name = "merchants",
		uniqueConstraints = {
				@UniqueConstraint(name = "uk_merchants_user_id", columnNames = "user_id"),
				@UniqueConstraint(name = "uk_merchants_merchant_code", columnNames = "merchant_code")
		}
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class Merchant {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false, updatable = false)
	private Long userId;

	@Column(name = "merchant_code", nullable = false, updatable = false, length = 50)
	private String merchantCode;

	@Column(name = "business_name", nullable = false, length = 150)
	private String businessName;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 30)
	@Builder.Default
	private MerchantStatus status = MerchantStatus.ACTIVE;

	@CreationTimestamp
	@Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
	private Instant createdAt;

	@UpdateTimestamp
	@Column(name = "updated_at", nullable = false, columnDefinition = "TIMESTAMP(6)")
	private Instant updatedAt;

	public void activate() {
		if (this.status == MerchantStatus.CLOSED) {
			throw new InvalidMerchantStateException("Cannot reactivate a CLOSED merchant");
		}
		this.status = MerchantStatus.ACTIVE;
	}

	public void suspend() {
		if (this.status == MerchantStatus.CLOSED) {
			throw new InvalidMerchantStateException("Cannot suspend a CLOSED merchant");
		}
		this.status = MerchantStatus.SUSPENDED;
	}

	public void close() {
		this.status = MerchantStatus.CLOSED;
	}
}