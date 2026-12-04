package com.fintech.walletservice.transaction.internal;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

interface TransactionRepository extends JpaRepository<Transaction, Long> {

	Optional<Transaction> findByReferenceId(String referenceId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints({@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000")})
	@Query("SELECT t FROM Transaction t WHERE t.referenceId = :referenceId")
	Optional<Transaction> findByReferenceIdForUpdate(@Param("referenceId") String referenceId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints({@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000")})
	@Query("SELECT t FROM Transaction t WHERE t.externalGatewayRef = :externalGatewayRef")
	Optional<Transaction> findByExternalGatewayRefForUpdate(@Param("externalGatewayRef") String externalGatewayRef);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints({@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000")})
	@Query("SELECT t FROM Transaction t WHERE t.id = :id")
	Optional<Transaction> findByIdForUpdate(@Param("id") Long id);

	Optional<Transaction> findByInitiatedByUserIdAndIdempotencyKey(Long initiatedByUserId, String idempotencyKey);

	@Query("""
	SELECT t FROM Transaction t
	WHERE t.status IN :statuses
	  AND t.updatedAt < :cutoff
	ORDER BY t.updatedAt ASC
	""")
	List<Transaction> findStuckTransactions(
			@Param("statuses") List<TransactionStatus> statuses,
			@Param("cutoff") Instant cutoff,
			Pageable pageable
	);

	@Query(
			value = """
				SELECT t.*
				FROM transactions t
				JOIN (
					SELECT id, created_at
					FROM transactions
					WHERE source_wallet_id IN (:walletIds)
					  AND (:type IS NULL OR type = :type)
					  AND (:status IS NULL OR status = :status)
					  AND (:fromUtc IS NULL OR created_at >= :fromUtc)
					  AND (:toUtc IS NULL OR created_at <= :toUtc)
					UNION
					SELECT id, created_at
					FROM transactions
					WHERE destination_wallet_id IN (:walletIds)
					  AND (:type IS NULL OR type = :type)
					  AND (:status IS NULL OR status = :status)
					  AND (:fromUtc IS NULL OR created_at >= :fromUtc)
					  AND (:toUtc IS NULL OR created_at <= :toUtc)
				) matched ON t.id = matched.id
				ORDER BY matched.created_at DESC, matched.id DESC
				""",
			countQuery = """
				SELECT COUNT(*)
				FROM (
					SELECT id
					FROM transactions
					WHERE source_wallet_id IN (:walletIds)
					  AND (:type IS NULL OR type = :type)
					  AND (:status IS NULL OR status = :status)
					  AND (:fromUtc IS NULL OR created_at >= :fromUtc)
					  AND (:toUtc IS NULL OR created_at <= :toUtc)
					UNION
					SELECT id
					FROM transactions
					WHERE destination_wallet_id IN (:walletIds)
					  AND (:type IS NULL OR type = :type)
					  AND (:status IS NULL OR status = :status)
					  AND (:fromUtc IS NULL OR created_at >= :fromUtc)
					  AND (:toUtc IS NULL OR created_at <= :toUtc)
				) total_matched
				""",
			nativeQuery = true
	)
	Page<Transaction> findHistoryForWallets(
			@Param("walletIds") List<Long> walletIds,
			@Param("type") String type,
			@Param("status") String status,
			@Param("fromUtc") LocalDateTime fromUtc,
			@Param("toUtc") LocalDateTime toUtc,
			Pageable pageable
	);
}