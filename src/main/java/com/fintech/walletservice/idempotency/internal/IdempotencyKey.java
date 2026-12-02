package com.fintech.walletservice.idempotency.internal;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;

@Entity
@Table(name = "idempotency_keys")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class IdempotencyKey {

	@EmbeddedId
	private IdempotencyKeyId id;

	@Column(name = "request_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
	private String requestHash;

	@Column(name = "lock_token", length = 36, columnDefinition = "CHAR(36)")
	private String lockToken;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 30)
	@Builder.Default
	private IdempotencyStatus status = IdempotencyStatus.IN_PROGRESS;

	@Column(name = "response_code")
	private Short responseCode;

	@Column(name = "response_body", columnDefinition = "JSON")
	private String responseBody;

	@CreationTimestamp
	@Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
	private Instant createdAt;

	@Column(name = "expires_at", nullable = false, columnDefinition = "TIMESTAMP(6)")
	private Instant expiresAt;

	public void markCompleted(int statusCode, String responseJson) {
		this.status = IdempotencyStatus.COMPLETED;
		this.responseCode = (short) statusCode;
		this.responseBody = responseJson;
	}

	public void markFailed() {
		this.status = IdempotencyStatus.FAILED;
	}
}