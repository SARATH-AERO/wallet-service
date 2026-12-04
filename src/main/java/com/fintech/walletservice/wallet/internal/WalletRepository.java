package com.fintech.walletservice.wallet.internal;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

interface WalletRepository extends JpaRepository<Wallet, Long> {

	List<Wallet> findAllByUserId(Long userId);

	Optional<Wallet> findByUserIdAndCurrency(Long userId, String currency);

	boolean existsByUserIdAndCurrency(Long userId, String currency);

	boolean existsByIdAndUserId(Long id, Long userId);


	/**
	 * Acquires row-level pessimistic write locks (SELECT ... FOR UPDATE) in ascending ID order
	 * to prevent database deadlocks during concurrent P2P transfers.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints({@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000")})
	@Query("SELECT w FROM Wallet w WHERE w.id IN :ids ORDER BY w.id ASC")
	List<Wallet> findAllByIdInForUpdate(@Param("ids") List<Long> ids);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints({@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000")})
	@Query("SELECT w FROM Wallet w WHERE w.id = :id")
	Optional<Wallet> findByIdForUpdate(@Param("id") Long id);


	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints({@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000")})
	@Query("""
    SELECT w FROM Wallet w
    WHERE w.userId IN :userIds
      AND w.currency = :currency
    ORDER BY w.id ASC
""")
	List<Wallet> findAllByUserIdsAndCurrencyForUpdate(
			@Param("userIds") List<Long> userIds,
			@Param("currency") String currency
	);

	interface WalletIdStatusView {
		Long getId();
		WalletStatus getStatus();
	}

	@Query("SELECT w.id AS id, w.status AS status FROM Wallet w WHERE w.userId = :userId AND w.currency = :currency")
	Optional<WalletIdStatusView> findIdAndStatusByUserIdAndCurrency(
			@Param("userId") Long userId,
			@Param("currency") String currency
	);

	@Query("SELECT w.id FROM Wallet w WHERE w.userId = :userId")
	List<Long> findIdsByUserId(@Param("userId") Long userId);

}
