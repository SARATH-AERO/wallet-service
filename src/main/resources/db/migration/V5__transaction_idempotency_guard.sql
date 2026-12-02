-- Enforce at most one transaction per (user, idempotency_key) at the DB level
ALTER TABLE transactions
    ADD COLUMN initiated_by_user_id BIGINT NULL AFTER reference_id,
    ADD COLUMN idempotency_key VARCHAR(64) NULL AFTER initiated_by_user_id,
    ADD CONSTRAINT fk_transactions_initiated_by_user
        FOREIGN KEY (initiated_by_user_id) REFERENCES users (id) ON DELETE RESTRICT,
    ADD CONSTRAINT uk_transactions_user_idem
        UNIQUE (initiated_by_user_id, idempotency_key);