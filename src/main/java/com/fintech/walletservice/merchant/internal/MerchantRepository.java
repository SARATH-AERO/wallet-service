package com.fintech.walletservice.merchant.internal;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

interface MerchantRepository extends JpaRepository<Merchant, Long> {

	Optional<Merchant> findByMerchantCode(String merchantCode);

	boolean existsByMerchantCode(String merchantCode);
}