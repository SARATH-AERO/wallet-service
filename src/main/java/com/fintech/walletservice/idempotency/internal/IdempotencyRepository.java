
package com.fintech.walletservice.idempotency.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

interface IdempotencyRepository extends JpaRepository<IdempotencyKey, IdempotencyKeyId> {

	@Modifying
	@Query(value = """
        INSERT IGNORE INTO idempotency_keys (user_id, idempotency_key, request_hash, lock_token, status, expires_at)
        VALUES (:userId, :key, :hash, :lockToken, 'IN_PROGRESS', :expiresAt)
        """, nativeQuery = true)
	int tryInsertClaim(
			@Param("userId") Long userId,
			@Param("key") String key,
			@Param("hash") String hash,
			@Param("lockToken") String lockToken,
			@Param("expiresAt") Instant expiresAt
	);

	@Modifying
	@Query(value = """
        UPDATE idempotency_keys
        SET lock_token = :newLockToken,
            created_at = CURRENT_TIMESTAMP(6),
            expires_at = :newExpiresAt
        WHERE user_id = :userId
          AND idempotency_key = :key
          AND status = 'IN_PROGRESS'
          AND created_at < :staleBefore
        """, nativeQuery = true)
	int tryReclaimStaleClaim(
			@Param("userId") Long userId,
			@Param("key") String key,
			@Param("newLockToken") String newLockToken,
			@Param("staleBefore") Instant staleBefore,
			@Param("newExpiresAt") Instant newExpiresAt
	);

	@Modifying
	@Query(value = """
        UPDATE idempotency_keys
        SET status = 'COMPLETED',
            response_code = :responseCode,
            response_body = :responseBody
        WHERE user_id = :userId
          AND idempotency_key = :key
          AND status = 'IN_PROGRESS'
          AND lock_token = :lockToken
        """, nativeQuery = true)
	int markCompletedIfOwner(
			@Param("userId") Long userId,
			@Param("key") String key,
			@Param("lockToken") String lockToken,
			@Param("responseCode") int responseCode,
			@Param("responseBody") String responseBody
	);

	@Modifying
	@Query(value = """
        UPDATE idempotency_keys
        SET status = 'FAILED'
        WHERE user_id = :userId
          AND idempotency_key = :key
          AND status = 'IN_PROGRESS'
          AND lock_token = :lockToken
        """, nativeQuery = true)
	int markFailedIfOwner(
			@Param("userId") Long userId,
			@Param("key") String key,
			@Param("lockToken") String lockToken
	);

	@Modifying
	@Query(value = "DELETE FROM idempotency_keys WHERE expires_at < UTC_TIMESTAMP(6) LIMIT :batchSize", nativeQuery = true)
	int deleteExpiredBatch(@Param("batchSize") int batchSize);
}