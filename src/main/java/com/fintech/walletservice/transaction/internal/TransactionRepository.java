package com.fintech.walletservice.transaction.internal;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

interface TransactionRepository extends JpaRepository<Transaction, Long> {

	Optional<Transaction> findByReferenceId(String referenceId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints({@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000")})
	@Query("SELECT t FROM Transaction t WHERE t.externalGatewayRef = :externalGatewayRef")
	Optional<Transaction> findByExternalGatewayRefForUpdate(@Param("externalGatewayRef") String externalGatewayRef);
}