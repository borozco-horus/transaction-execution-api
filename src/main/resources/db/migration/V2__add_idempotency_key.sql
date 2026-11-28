-- Spec A9: the key is globally unique; key and request hash are both null or both set.
ALTER TABLE transactions
    ADD COLUMN idempotency_key VARCHAR(64),
    ADD COLUMN request_hash    BYTEA,
    ADD CONSTRAINT transactions_idempotency_key_key UNIQUE (idempotency_key),
    ADD CONSTRAINT transactions_idempotency_pair
        CHECK ((idempotency_key IS NULL) = (request_hash IS NULL)),
    ADD CONSTRAINT transactions_request_hash_length CHECK (octet_length(request_hash) = 32);
