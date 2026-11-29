# Transaction query: EXPLAIN ANALYZE evidence

Acceptance criterion 34 (spec D11): on 1,000,000 synthetic rows, the `accountId`-filtered and the unfiltered `GET /transactions` queries use the D11 indexes, and there is no index on `status` or `type`. This is documented evidence, not an automated test.

## Reproduce

PostgreSQL 18.7 (Debian 18.7-1.pgdg13+5), image `postgres:18.7` (ADR 0003), default configuration, 2026-11-28, on a shared local development machine (16 CPUs, 30 GiB). Each query ran three times in one session; the lines below are from the third (warm) run, copied from `psql` output.

```sh
docker run -d --rm --name txq-explain -e POSTGRES_PASSWORD="$(openssl rand -hex 16)" postgres:18.7
cat src/main/resources/db/migration/V1__create_transactions.sql src/main/resources/db/migration/V2__add_idempotency_key.sql \
  | docker exec -i txq-explain psql -U postgres -v ON_ERROR_STOP=1
docker exec -i txq-explain psql -U postgres -v ON_ERROR_STOP=1 < generate.sql   # the script below
```

```sql
SELECT setseed(0.42);
INSERT INTO transactions (id, account_id, type, amount, currency, description, status, created_at,
  provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message)
SELECT gen_random_uuid(), s.account_id, s.type, s.amount, 'MXN', NULL, s.status, s.created_at,
       CASE WHEN s.status = 'EXECUTED' THEN 'prov-' || s.n END,
       CASE WHEN s.status = 'EXECUTED' THEN round((random() * 1000000)::numeric, 2) END,
       CASE WHEN s.status = 'EXECUTED' THEN s.created_at + interval '150 milliseconds' END,
       CASE WHEN s.status = 'REJECTED' THEN 'INSUFFICIENT_FUNDS' END,
       CASE WHEN s.status = 'REJECTED' THEN 'Insufficient funds' END
FROM (SELECT n,
             CASE WHEN n <= 10000 THEN 'acc-hot'
                  ELSE 'acc-' || lpad((1 + floor(random() * 10000))::int::text, 5, '0') END AS account_id,
             CASE WHEN random() < 0.5 THEN 'CREDIT' ELSE 'DEBIT' END AS type,
             round((1.01 + random() * (10000.00 - 1.01))::numeric, 2) AS amount,
             CASE WHEN r < 0.90 THEN 'EXECUTED' WHEN r < 0.97 THEN 'REJECTED' WHEN r < 0.99 THEN 'UNKNOWN'
                  WHEN r < 0.995 THEN 'FAILED' ELSE 'PENDING' END AS status,
             timestamptz '2026-11-01 00:00:00+00' + random() * interval '30 days' AS created_at
      FROM (SELECT n, random() AS r FROM generate_series(1, 1000000) AS n) AS g) AS s;
VACUUM ANALYZE transactions;
```

Resulting data: 1,000,000 rows over 10,001 accounts. 10,000 accounts `acc-00001`..`acc-10000` have about 99 rows each (`acc-00042`: 113), and the hot account `acc-hot` has 10,000. Type: 500,197 CREDIT, 499,803 DEBIT. Status: EXECUTED 89.97%, REJECTED 7.01%, UNKNOWN 2.03%, FAILED 0.50%, PENDING 0.49%. `created_at` spans 2026-11-01 to 2026-11-30 UTC. Only the UUIDs are not seeded, so index sizes vary slightly between runs (table 127 MB, indexes 165 MB here).

Indexes (`\d transactions`). The two D11 indexes, the primary key and the idempotency unique constraint exist; there is none on `status` or `type`:

```
"transactions_pkey" PRIMARY KEY, btree (id)
"transactions_account_created_idx" btree (account_id, created_at DESC, id DESC)
"transactions_created_idx" btree (created_at DESC, id DESC)
"transactions_idempotency_key_key" UNIQUE CONSTRAINT, btree (idempotency_key)
```

## Queries

Every query has the shape of `JdbcTransactionRepository.find`, prefixed with `EXPLAIN (ANALYZE, BUFFERS)`: `SELECT id, account_id, type, amount, currency, description, status, created_at, provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message FROM transactions [WHERE ...] ORDER BY created_at DESC, id DESC LIMIT 21 OFFSET <n>` (`LIMIT` is the page limit + 1).

| # | `WHERE` / `OFFSET` | Plan lines | Conclusion |
|---|---|---|---|
| 1 | none / 0 | `Index Scan using transactions_created_idx ... (actual ... rows=21.00 loops=1)`; `Execution Time: 0.012 ms` | The unfiltered first page reads 21 rows from `transactions_created_idx` without a sort node. |
| 2 | `account_id = 'acc-00042'` / 0 | `Index Scan using transactions_account_created_idx ... (actual ... rows=21.00 loops=1)`; `Index Cond: ((account_id)::text = 'acc-00042'::text)`; `Execution Time: 0.020 ms` | A typical account's first page reads 21 rows from `transactions_account_created_idx` without a sort node. |
| 3a | `account_id = 'acc-hot'` / 0 | `Index Scan using transactions_account_created_idx ... (actual ... rows=21.00 loops=1)`; `Execution Time: 0.015 ms` | Same as 2: 21 rows read, although the account has 10,000. |
| 3b | `account_id = 'acc-hot'` / 9980 | `Sort  (...)`; `Sort Key: created_at DESC, id DESC`; `Bitmap Index Scan on transactions_account_created_idx ... (actual ... rows=10000.00 loops=1)`; `Execution Time: 4.702 ms` | On a deep page the planner uses the account index only for the condition: it reads all 10,000 rows of the account, sorts them and discards 9,980. |
| 4 | `account_id = $1` (generic plan) / 0 | `Index Scan using transactions_account_created_idx ... (actual ... rows=21.00 loops=1)`; `Index Cond: ((account_id)::text = $1)`; `Execution Time: 0.014 ms` | With a bind parameter and `plan_cache_mode = force_generic_plan` (run as `PREPARE q(text, int, bigint)` + `EXECUTE q('acc-00042', 21, 0)`), the account index is still used, without a sort node. |
| 5a | `status = 'FAILED'` / 0 | `Index Scan using transactions_created_idx ...`; `Filter: ((status)::text = 'FAILED'::text)`; `Rows Removed by Filter: 3670`; `Execution Time: 0.672 ms` | Informational: without an index on `status`, the date index is walked and 3,670 rows are discarded to find 21. |
| 5b | `acc-hot` + `EXECUTED` + `CREDIT` / 0 | `Index Scan using transactions_account_created_idx ...`; `Filter: (((status)::text = 'EXECUTED'::text) AND ((type)::text = 'CREDIT'::text))`; `Rows Removed by Filter: 26`; `Execution Time: 0.023 ms` | Informational: `account_id` uses the index, `status` and `type` are filters. |
| 6 | none / 500000 | `Index Scan using transactions_created_idx ... (actual ... rows=500021.00 loops=1)`; `Execution Time: 197.620 ms` | Informational: an unfiltered deep page produces and discards 500,000 index entries (the three runs took 259, 187 and 198 ms). |

Queries 1, 2, 3a and 4 satisfy AC 34. Query 3b still uses `transactions_account_created_idx`, but through a bitmap scan followed by a sort.

## Reconciliation index (AC 62, spec D11)

Same data set and method, 2026-11-29. Query: the `find` shape above with `WHERE status = 'UNKNOWN'`, `LIMIT 21 OFFSET 0`, before and after running migration V3 (`transactions_reconciliation_idx` on `(created_at DESC, id DESC) WHERE status IN ('UNKNOWN', 'PENDING')`) followed by `ANALYZE transactions`. Third (warm) run of each.

| When | Plan lines |
|---|---|
| Before V3 | `Index Scan using transactions_created_idx ...`; `Filter: ((status)::text = 'UNKNOWN'::text)`; `Rows Removed by Filter: 962`; `Buffers: shared hit=991`; `Execution Time: 0.189 ms` |
| After V3 | `Index Scan using transactions_reconciliation_idx on transactions  (cost=0.29..57567.53 rows=20400 width=638) (actual time=0.003..0.009 rows=21.00 loops=1)`; `Filter: ((status)::text = 'UNKNOWN'::text)`; `Rows Removed by Filter: 4`; `Buffers: shared hit=27`; `Execution Time: 0.014 ms` |

The first page of `?status=UNKNOWN` reads 27 buffers instead of 991 and has no sort node. The index holds the 25,152 `UNKNOWN` and `PENDING` rows in 1008 kB; `transactions_created_idx` is 51 MB. `status = 'PENDING'` uses it too, and `status = 'EXECUTED'` still uses `transactions_created_idx`.

Limits of this index:
- The remaining filter discards the rows of the other status (4 here; 83 for `PENDING`, the rarer one).
- The planner can use a partial index only when it knows the value. With a bind parameter (`PREPARE` + `EXECUTE q('UNKNOWN', 21, 0)`) the default `plan_cache_mode` kept choosing a custom plan on the index over seven executions; with `plan_cache_mode = force_generic_plan` it fell back to `transactions_created_idx` (991 buffers).
- A deep page (`OFFSET 9980`) uses the index through a bitmap scan and a sort of the 20,260 `UNKNOWN` rows (48.9 ms on the first, cold run).

## Limits

| Limit | Evidence |
|---|---|
| Offset pagination cost grows with the offset | Queries 3b and 6 |
| A `status` or `type` filter without `accountId` has no index | Query 5a |
| A single warm-cache session on a shared machine; timings are indicative only | Method above |
| Not measured: concurrency, cold cache, other data distributions, production hardware | None |
