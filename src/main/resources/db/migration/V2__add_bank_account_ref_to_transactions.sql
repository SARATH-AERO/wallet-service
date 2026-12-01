ALTER TABLE transactions
    ADD COLUMN bank_account_ref VARCHAR(100) NULL AFTER external_gateway_ref;