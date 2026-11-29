-- Spec D11: rows waiting for reconciliation, newest first. Partial, so it holds only those rows.
CREATE INDEX transactions_reconciliation_idx ON transactions (created_at DESC, id DESC)
    WHERE status IN ('UNKNOWN', 'PENDING');
