-- ============================================================================
-- V3__merchant_and_refund_schema.sql
-- Merchant accounts, partial refund tracking, and transaction parent linkage
-- ============================================================================

-- 1. Seed ROLE_MERCHANT
INSERT INTO roles (name) VALUES ('ROLE_MERCHANT');

-- 2. Create merchants table
CREATE TABLE merchants (
                           id BIGINT AUTO_INCREMENT PRIMARY KEY,
                           user_id BIGINT NOT NULL,
                           merchant_code VARCHAR(50) NOT NULL,
                           business_name VARCHAR(150) NOT NULL,
                           status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',
                           created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                           updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),

                           CONSTRAINT uk_merchants_user_id UNIQUE (user_id),
                           CONSTRAINT uk_merchants_merchant_code UNIQUE (merchant_code),
                           CONSTRAINT fk_merchants_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT,
                           CONSTRAINT chk_merchants_status CHECK (status IN ('ACTIVE', 'SUSPENDED', 'CLOSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 3. Alter transactions for MERCHANT_PAYMENT, REVERSAL, parent linkage, and partial refunds
ALTER TABLE transactions
DROP CHECK chk_transactions_type,
    ADD CONSTRAINT chk_transactions_type CHECK (
        type IN ('P2P_TRANSFER', 'ADD_MONEY', 'WITHDRAWAL', 'MERCHANT_PAYMENT', 'REFUND', 'REVERSAL')
    );

ALTER TABLE transactions
    ADD COLUMN parent_transaction_id BIGINT NULL AFTER bank_account_ref,
    ADD COLUMN refunded_amount DECIMAL(19, 4) NOT NULL DEFAULT 0.0000 AFTER amount;

ALTER TABLE transactions
    ADD CONSTRAINT fk_transactions_parent FOREIGN KEY (parent_transaction_id) REFERENCES transactions (id) ON DELETE RESTRICT,
    ADD CONSTRAINT chk_transactions_refunded_amount CHECK (refunded_amount >= 0.0000 AND refunded_amount <= amount),
    ADD INDEX idx_transactions_parent_id (parent_transaction_id);