-- 1. Add fencing token to prevent stalled workers from overwriting reclaimed idempotency keys
ALTER TABLE idempotency_keys
    ADD COLUMN lock_token CHAR(36) NULL AFTER request_hash;

-- 2. Store merchant_code on MERCHANT_PAYMENT and REFUND rows for statement display
ALTER TABLE transactions
    ADD COLUMN merchant_code VARCHAR(50) NULL AFTER bank_account_ref;