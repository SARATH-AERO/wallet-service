package com.fintech.walletservice.ledger.internal;

import org.springframework.data.jpa.repository.JpaRepository;

interface LedgerRepository extends JpaRepository<LedgerEntry, Long> {
}