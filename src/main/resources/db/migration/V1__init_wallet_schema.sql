-- ============================================================================
-- V1__init_wallet_schema.sql
-- Digital Wallet & Double-Entry Ledger Schema (MySQL 8.0+ & Hibernate Ready)
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 1. IDENTITY & ACCESS (users, roles, user_roles)
-- ----------------------------------------------------------------------------

CREATE TABLE users (
                       id BIGINT AUTO_INCREMENT PRIMARY KEY,
                       name VARCHAR(100) NOT NULL,
                       email VARCHAR(255) NOT NULL,
                       mobile_number VARCHAR(20) NOT NULL,
                       password_hash VARCHAR(255) NOT NULL,
                       status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',
                       created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                       updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),

                       CONSTRAINT uk_users_email UNIQUE (email),
                       CONSTRAINT uk_users_mobile UNIQUE (mobile_number),
                       CONSTRAINT chk_users_status CHECK (status IN ('ACTIVE', 'BLOCKED', 'CLOSED', 'SYSTEM'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE roles (
                       id BIGINT AUTO_INCREMENT PRIMARY KEY,
                       name VARCHAR(50) NOT NULL,

                       CONSTRAINT uk_roles_name UNIQUE (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE user_roles (
                            user_id BIGINT NOT NULL,
                            role_id BIGINT NOT NULL,

                            PRIMARY KEY (user_id, role_id),
                            CONSTRAINT fk_user_roles_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
                            CONSTRAINT fk_user_roles_role FOREIGN KEY (role_id) REFERENCES roles (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- ----------------------------------------------------------------------------
-- 2. WALLET & BALANCE (wallets)
-- ----------------------------------------------------------------------------

CREATE TABLE wallets (
                         id BIGINT AUTO_INCREMENT PRIMARY KEY,
                         user_id BIGINT NOT NULL,
                         currency CHAR(3) NOT NULL DEFAULT 'INR',
                         balance DECIMAL(19, 4) NOT NULL DEFAULT 0.0000,
                         blocked_amount DECIMAL(19, 4) NOT NULL DEFAULT 0.0000,
                         status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',
                         version BIGINT NOT NULL DEFAULT 0,
                         created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                         updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),

                         CONSTRAINT uk_wallets_user_currency UNIQUE (user_id, currency),
                         CONSTRAINT fk_wallets_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT,

    -- Status & Financial Invariants
                         CONSTRAINT chk_wallets_status CHECK (status IN ('ACTIVE', 'FROZEN', 'CLOSED')),
                         CONSTRAINT chk_wallets_balance_non_negative CHECK (balance >= 0.0000),
                         CONSTRAINT chk_wallets_blocked_non_negative CHECK (blocked_amount >= 0.0000),
                         CONSTRAINT chk_wallets_available_balance CHECK (balance >= blocked_amount)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- ----------------------------------------------------------------------------
-- 3. BUSINESS OPERATIONS (transactions)
-- ----------------------------------------------------------------------------

CREATE TABLE transactions (
                              id BIGINT AUTO_INCREMENT PRIMARY KEY,
                              reference_id VARCHAR(64) NOT NULL,
                              type VARCHAR(30) NOT NULL,
                              source_wallet_id BIGINT NOT NULL,
                              destination_wallet_id BIGINT NULL, -- Nullable to support future external bank withdrawals
                              amount DECIMAL(19, 4) NOT NULL,
                              currency CHAR(3) NOT NULL DEFAULT 'INR',
                              status VARCHAR(30) NOT NULL DEFAULT 'INITIATED',
                              external_gateway_ref VARCHAR(128) NULL,
                              failure_reason TEXT NULL,
                              created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                              updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),

                              CONSTRAINT uk_transactions_reference_id UNIQUE (reference_id),
                              CONSTRAINT uk_transactions_gateway_ref UNIQUE (external_gateway_ref),
                              CONSTRAINT fk_transactions_source_wallet FOREIGN KEY (source_wallet_id) REFERENCES wallets (id) ON DELETE RESTRICT,
                              CONSTRAINT fk_transactions_dest_wallet FOREIGN KEY (destination_wallet_id) REFERENCES wallets (id) ON DELETE RESTRICT,

                              CONSTRAINT chk_transactions_type CHECK (type IN ('P2P_TRANSFER', 'ADD_MONEY', 'WITHDRAWAL', 'REFUND')),
                              CONSTRAINT chk_transactions_status CHECK (status IN ('INITIATED', 'PENDING', 'SUCCESS', 'FAILED', 'REVERSED')),
                              CONSTRAINT chk_transactions_amount_positive CHECK (amount > 0.0000),
                              CONSTRAINT chk_transactions_distinct_wallets CHECK (
                                  destination_wallet_id IS NULL OR source_wallet_id <> destination_wallet_id
                                  ),

    -- Query optimization indexes for wallet transaction history
                              INDEX idx_transactions_source_created (source_wallet_id, created_at DESC),
                              INDEX idx_transactions_dest_created (destination_wallet_id, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- ----------------------------------------------------------------------------
-- 4. DOUBLE-ENTRY ACCOUNTING (ledger_entries)
-- ----------------------------------------------------------------------------

CREATE TABLE ledger_entries (
                                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                                transaction_id BIGINT NOT NULL,
                                wallet_id BIGINT NOT NULL,
                                entry_type VARCHAR(30) NOT NULL,
                                amount DECIMAL(19, 4) NOT NULL,
                                balance_after DECIMAL(19, 4) NOT NULL,
                                currency CHAR(3) NOT NULL DEFAULT 'INR',
                                created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),

                                CONSTRAINT fk_ledger_transaction FOREIGN KEY (transaction_id) REFERENCES transactions (id) ON DELETE RESTRICT,
                                CONSTRAINT fk_ledger_wallet FOREIGN KEY (wallet_id) REFERENCES wallets (id) ON DELETE RESTRICT,

    -- Duplicate-posting guard: prevents double DEBIT or double CREDIT for the same wallet & transaction
                                CONSTRAINT uk_ledger_txn_wallet_type UNIQUE (transaction_id, wallet_id, entry_type),

                                CONSTRAINT chk_ledger_entry_type CHECK (entry_type IN ('DEBIT', 'CREDIT')),
                                CONSTRAINT chk_ledger_amount_positive CHECK (amount > 0.0000),

    -- Fast O(log n) index scans for paginated passbook/statement queries
                                INDEX idx_ledger_wallet_created (wallet_id, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- ----------------------------------------------------------------------------
-- 5. API RETRY & DEDUPLICATION (idempotency_keys)
-- ----------------------------------------------------------------------------

CREATE TABLE idempotency_keys (
                                  user_id BIGINT NOT NULL,
                                  idempotency_key VARCHAR(64) NOT NULL,
                                  request_hash CHAR(64) NOT NULL,
                                  status VARCHAR(30) NOT NULL DEFAULT 'IN_PROGRESS',
                                  response_code SMALLINT NULL,
                                  response_body JSON NULL,
                                  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                                  expires_at TIMESTAMP(6) NOT NULL,

                                  PRIMARY KEY (user_id, idempotency_key),
                                  CONSTRAINT fk_idempotency_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
                                  CONSTRAINT chk_idempotency_status CHECK (status IN ('IN_PROGRESS', 'COMPLETED', 'FAILED')),

    -- TTL index for scheduled batch deletion of expired keys
                                  INDEX idx_idempotency_expires_at (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- ----------------------------------------------------------------------------
-- 6. SEED DATA (Roles & System Gateway Escrow Wallet)
-- ----------------------------------------------------------------------------

INSERT INTO roles (id, name) VALUES
                                 (1, 'ROLE_USER'),
                                 (2, 'ROLE_ADMIN'),
                                 (3, 'ROLE_SYSTEM');

-- System account representing external payment gateways (Razorpay/Stripe/Bank)
INSERT INTO users (id, name, email, mobile_number, password_hash, status) VALUES
    (1, 'System Gateway Escrow', 'gateway-escrow@system.internal', '0000000000', 'SYSTEM_NO_LOGIN', 'SYSTEM');

INSERT INTO user_roles (user_id, role_id) VALUES (1, 3);

-- Seeded with high liquidity buffer so CHECK (balance >= 0) holds during ADD_MONEY debits
INSERT INTO wallets (id, user_id, currency, balance, blocked_amount, status) VALUES
    (1, 1, 'INR', 999999999999.0000, 0.0000, 'ACTIVE');
