package com.fintech.walletservice.idempotency.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

interface IdempotencyRepository extends JpaRepository<IdempotencyKey, IdempotencyKeyId> {

	@Modifying
	@Query(value = """
        INSERT IGNORE INTO idempotency_keys (user_id, idempotency_key, request_hash, status, expires_at)
        VALUES (:userId, :key, :hash, 'IN_PROGRESS', :expiresAt)
        """, nativeQuery = true)
	int tryInsertClaim(
			@Param("userId") Long userId,
			@Param("key") String key,
			@Param("hash") String hash,
			@Param("expiresAt") Instant expiresAt
	);

	@Modifying
	@Query(value = """
        UPDATE idempotency_keys
        SET created_at = CURRENT_TIMESTAMP(6),
            expires_at = :newExpiresAt
        WHERE user_id = :userId
          AND idempotency_key = :key
          AND status = 'IN_PROGRESS'
          AND created_at < :staleBefore
        """, nativeQuery = true)
	int tryReclaimStaleClaim(
			@Param("userId") Long userId,
			@Param("key") String key,
			@Param("staleBefore") Instant staleBefore,
			@Param("newExpiresAt") Instant newExpiresAt
	);
}