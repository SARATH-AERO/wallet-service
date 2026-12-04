-- Composite index for fast reconciliation scans on stuck INITIATED/PENDING rows
CREATE INDEX idx_transactions_status_updated
    ON transactions (status, updated_at);

-- ShedLock distributed lock table for multi-instance scheduled jobs
CREATE TABLE shedlock (
                          name VARCHAR(64) NOT NULL,
                          lock_until TIMESTAMP(3) NOT NULL,
                          locked_at TIMESTAMP(3) NOT NULL,
                          locked_by VARCHAR(255) NOT NULL,
                          PRIMARY KEY (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;