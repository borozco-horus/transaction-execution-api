CREATE TABLE transactions (
    id                      UUID          PRIMARY KEY,
    account_id              VARCHAR(64)   NOT NULL,
    type                    VARCHAR(6)    NOT NULL CHECK (type IN ('CREDIT', 'DEBIT')),
    amount                  NUMERIC(19,2) NOT NULL,
    currency                VARCHAR(3)    NOT NULL CHECK (currency = 'MXN'),
    description             VARCHAR(255),
    status                  VARCHAR(8)    NOT NULL
        CHECK (status IN ('PENDING', 'EXECUTED', 'REJECTED', 'UNKNOWN', 'FAILED')),
    created_at              TIMESTAMPTZ   NOT NULL,
    provider_transaction_id VARCHAR(128),
    balance_after           NUMERIC(19,2),
    executed_at             TIMESTAMPTZ,
    rejection_code          VARCHAR(64),
    rejection_message       VARCHAR(512),
    -- Spec D4: provider values exist only for EXECUTED, rejection values only for REJECTED.
    CONSTRAINT transactions_executed_values CHECK (
        CASE WHEN status = 'EXECUTED'
            THEN provider_transaction_id IS NOT NULL AND balance_after IS NOT NULL
                AND executed_at IS NOT NULL
            ELSE provider_transaction_id IS NULL AND balance_after IS NULL AND executed_at IS NULL
        END),
    CONSTRAINT transactions_rejected_values CHECK (
        CASE WHEN status = 'REJECTED'
            THEN rejection_code IS NOT NULL
            ELSE rejection_code IS NULL AND rejection_message IS NULL
        END)
);

-- Spec D11: the only query indexes.
CREATE INDEX transactions_account_created_idx ON transactions (account_id, created_at DESC, id DESC);
CREATE INDEX transactions_created_idx ON transactions (created_at DESC, id DESC);
