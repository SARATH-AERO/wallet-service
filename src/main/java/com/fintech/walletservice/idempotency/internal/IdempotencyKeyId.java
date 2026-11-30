package com.fintech.walletservice.idempotency.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.*;

import java.io.Serializable;

@Embeddable
@Getter
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
public class IdempotencyKeyId implements Serializable {

	@Column(name = "user_id", nullable = false)
	private Long userId;

	@Column(name = "idempotency_key", nullable = false, length = 64)
	private String idempotencyKey;
}