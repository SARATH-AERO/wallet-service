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

	@Query("""
		SELECT t FROM Transaction t
		WHERE (t.sourceWalletId IN :walletIds OR t.destinationWalletId IN :walletIds)
		  AND (:type IS NULL OR t.type = :type)
		  AND (:status IS NULL OR t.status = :status)
		  AND (:from IS NULL OR t.createdAt >= :from)
		  AND (:to IS NULL OR t.createdAt <= :to)
		""")
	Page<Transaction> findHistoryForWallets(
			@Param("walletIds") List<Long> walletIds,
			@Param("type") TransactionType type,
			@Param("status") TransactionStatus status,
			@Param("from") Instant from,
			@Param("to") Instant to,
			Pageable pageable
	);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints({@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000")})
	@Query("SELECT t FROM Transaction t WHERE t.id = :id")
	Optional<Transaction> findByIdForUpdate(@Param("id") Long id);

	Optional<Transaction> findByInitiatedByUserIdAndIdempotencyKey(Long initiatedByUserId, String idempotencyKey);
}