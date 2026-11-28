# Transaction query: EXPLAIN ANALYZE evidence

## Purpose

Acceptance criterion 34 of `docs/specs/transaction-execution.md`: on 1,000,000 synthetic rows, the `accountId`-filtered query and the unfiltered query of `GET /transactions` use the D11 indexes, and there are no indexes on `status` or `type`. The queries below have the column list and clause shape of `JdbcTransactionRepository.find` (`LIMIT` is the page limit + 1). This is documented evidence, not an automated test.

## Environment

- Image: `postgres:18.7` (ADR 0003), throwaway container `txq-explain`, default configuration.
- Date: 2026-11-28.
- Machine: local development machine (16 logical CPUs, 30 GiB RAM) shared with other workloads. Not a benchmark.
- Schema: `V1__create_transactions.sql` and `V2__add_idempotency_key.sql` piped into `psql` unchanged, so the indexes are the Flyway ones.
- Method: every query was run three times in one session; the plan shown is the third run (warm cache). Plans and statistics are pasted from the `psql` output without edits.

```
                                                      version
--------------------------------------------------------------------------------------------------------------------
 PostgreSQL 18.7 (Debian 18.7-1.pgdg13+5) on x86_64-pc-linux-gnu, compiled by gcc (Debian 14.2.0-19) 14.2.0, 64-bit
(1 row)
```

## Data distribution

- 1,000,000 rows: 990,000 rows spread uniformly at random over 10,000 accounts `acc-00001`..`acc-10000` (about 99 each), plus the hot account `acc-hot` with 10,000 rows.
- `type` 50/50 CREDIT/DEBIT. `status` EXECUTED 90%, REJECTED 7%, UNKNOWN 2%, FAILED 0.5%, PENDING 0.5%, with the provider or rejection columns that the V1 CHECK constraints require.
- `amount` NUMERIC(19,2) between 1.01 and 10000.00, currency MXN, `created_at` uniform over 30 days from 2026-11-01 UTC with microsecond precision, `id` from `gen_random_uuid()`. Everything except the UUIDs is seeded with `setseed(0.42)`.
- Typical account used below: `acc-00042`.

Measured after generation:

```
 total_rows | accounts
------------+----------
    1000000 |    10001
(1 row)

 hot_rows
----------
    10000
(1 row)

 acc_00042_rows
----------------
            113
(1 row)

  type  | count
--------+--------
 CREDIT | 500197
 DEBIT  | 499803
(2 rows)

  status  | count  |  pct
----------+--------+-------
 EXECUTED | 899710 | 89.97
 REJECTED |  70110 |  7.01
 UNKNOWN  |  20260 |  2.03
 FAILED   |   5028 |  0.50
 PENDING  |   4892 |  0.49
(5 rows)

 min  |   max    |              min              |              max
------+----------+-------------------------------+-------------------------------
 1.03 | 10000.00 | 2026-11-01 00:00:00.385612+00 | 2026-11-30 23:59:59.018879+00
(1 row)
```

## Generation script

Schema and data, from the repository root:

```sh
docker run -d --rm --name txq-explain -e POSTGRES_PASSWORD="$(openssl rand -hex 16)" postgres:18.7
cat src/main/resources/db/migration/V1__create_transactions.sql src/main/resources/db/migration/V2__add_idempotency_key.sql \
  | docker exec -i txq-explain psql -U postgres -v ON_ERROR_STOP=1
docker exec -i txq-explain psql -U postgres -v ON_ERROR_STOP=1 < generate.sql   # the script below
```

```sql
SELECT setseed(0.42);

INSERT INTO transactions (id, account_id, type, amount, currency, description, status, created_at,
                          provider_transaction_id, balance_after, executed_at,
                          rejection_code, rejection_message)
SELECT gen_random_uuid(),
       s.account_id,
       s.type,
       s.amount,
       'MXN',
       NULL,
       s.status,
       s.created_at,
       CASE WHEN s.status = 'EXECUTED' THEN 'prov-' || s.n END,
       CASE WHEN s.status = 'EXECUTED' THEN round((random() * 1000000)::numeric, 2) END,
       CASE WHEN s.status = 'EXECUTED' THEN s.created_at + interval '150 milliseconds' END,
       CASE WHEN s.status = 'REJECTED' THEN 'INSUFFICIENT_FUNDS' END,
       CASE WHEN s.status = 'REJECTED' THEN 'Insufficient funds' END
FROM (
    SELECT n,
           CASE WHEN n <= 10000 THEN 'acc-hot'
                ELSE 'acc-' || lpad((1 + floor(random() * 10000))::int::text, 5, '0') END AS account_id,
           CASE WHEN random() < 0.5 THEN 'CREDIT' ELSE 'DEBIT' END AS type,
           round((1.01 + random() * (10000.00 - 1.01))::numeric, 2) AS amount,
           CASE WHEN r < 0.90 THEN 'EXECUTED'
                WHEN r < 0.97 THEN 'REJECTED'
                WHEN r < 0.99 THEN 'UNKNOWN'
                WHEN r < 0.995 THEN 'FAILED'
                ELSE 'PENDING' END AS status,
           timestamptz '2026-11-01 00:00:00+00' + random() * interval '30 days' AS created_at
    FROM (SELECT n, random() AS r FROM generate_series(1, 1000000) AS n) AS g
) AS s;

VACUUM ANALYZE transactions;
```

## Index list

Sizes after `VACUUM ANALYZE`:

```
 table_size | indexes_size
------------+--------------
 127 MB     | 165 MB
(1 row)

              index               |  size
----------------------------------+---------
 transactions_account_created_idx | 71 MB
 transactions_created_idx         | 51 MB
 transactions_idempotency_key_key | 6312 kB
 transactions_pkey                | 37 MB
(4 rows)
```

Indexes from `\d transactions` (constraints omitted):

```
Indexes:
    "transactions_pkey" PRIMARY KEY, btree (id)
    "transactions_account_created_idx" btree (account_id, created_at DESC, id DESC)
    "transactions_created_idx" btree (created_at DESC, id DESC)
    "transactions_idempotency_key_key" UNIQUE CONSTRAINT, btree (idempotency_key)
```

The two D11 indexes exist next to the primary key and the idempotency-key unique constraint. There is no index on `status` or `type`.

## Queries

### 1. Unfiltered, page 1, limit 20

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, account_id, type, amount, currency, description, status, created_at,
  provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message
FROM transactions ORDER BY created_at DESC, id DESC
LIMIT 21 OFFSET 0;
```

Plan (run 3):

```
                                                                          QUERY PLAN
--------------------------------------------------------------------------------------------------------------------------------------------------------------
 Limit  (cost=0.42..2.65 rows=21 width=638) (actual time=0.003..0.008 rows=21.00 loops=1)
   Buffers: shared hit=24
   ->  Index Scan using transactions_created_idx on transactions  (cost=0.42..105987.79 rows=1000000 width=638) (actual time=0.003..0.007 rows=21.00 loops=1)
         Index Searches: 1
         Buffers: shared hit=24
 Planning Time: 0.016 ms
 Execution Time: 0.012 ms
(7 rows)
```

Reading: index scan on `transactions_created_idx`, no sort, 21 rows read from the index, no filter.

### 2. Typical account (113 rows), page 1

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, account_id, type, amount, currency, description, status, created_at,
  provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message
FROM transactions WHERE account_id = 'acc-00042' ORDER BY created_at DESC, id DESC
LIMIT 21 OFFSET 0;
```

Plan (run 3):

```
                                                                          QUERY PLAN
---------------------------------------------------------------------------------------------------------------------------------------------------------------
 Limit  (cost=0.42..85.57 rows=21 width=638) (actual time=0.008..0.015 rows=21.00 loops=1)
   Buffers: shared hit=24
   ->  Index Scan using transactions_account_created_idx on transactions  (cost=0.42..405.90 rows=100 width=638) (actual time=0.008..0.013 rows=21.00 loops=1)
         Index Cond: ((account_id)::text = 'acc-00042'::text)
         Index Searches: 1
         Buffers: shared hit=24
 Planning Time: 0.031 ms
 Execution Time: 0.020 ms
(8 rows)
```

Reading: index scan on `transactions_account_created_idx` with `Index Cond` on `account_id`, no sort, 21 rows read.

### 3a. Hot account (10,000 rows), page 1

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, account_id, type, amount, currency, description, status, created_at,
  provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message
FROM transactions WHERE account_id = 'acc-hot' ORDER BY created_at DESC, id DESC
LIMIT 21 OFFSET 0;
```

Plan (run 3):

```
                                                                            QUERY PLAN
------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Limit  (cost=0.42..66.62 rows=21 width=638) (actual time=0.005..0.011 rows=21.00 loops=1)
   Buffers: shared hit=24
   ->  Index Scan using transactions_account_created_idx on transactions  (cost=0.42..29733.09 rows=9433 width=638) (actual time=0.005..0.010 rows=21.00 loops=1)
         Index Cond: ((account_id)::text = 'acc-hot'::text)
         Index Searches: 1
         Buffers: shared hit=24
 Planning Time: 0.025 ms
 Execution Time: 0.015 ms
(8 rows)
```

Reading: same index and shape as query 2, 21 rows read although the account has 10,000.

### 3b. Hot account, page 500 (OFFSET 9980)

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, account_id, type, amount, currency, description, status, created_at,
  provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message
FROM transactions WHERE account_id = 'acc-hot' ORDER BY created_at DESC, id DESC
LIMIT 21 OFFSET 9980;
```

Plan (run 3):

```
                                                                              QUERY PLAN
-----------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Limit  (cost=17327.55..17327.66 rows=1 width=638) (actual time=4.010..4.691 rows=20.00 loops=1)
   Buffers: shared hit=314
   ->  Gather Merge  (cost=16229.04..17327.55 rows=9432 width=638) (actual time=2.745..4.457 rows=10000.00 loops=1)
         Workers Planned: 2
         Workers Launched: 2
         Buffers: shared hit=314
         ->  Sort  (cost=15229.01..15238.84 rows=3930 width=638) (actual time=1.235..1.350 rows=3333.33 loops=3)
               Sort Key: created_at DESC, id DESC
               Sort Method: quicksort  Memory: 1191kB
               Buffers: shared hit=314
               Worker 0:  Sort Method: quicksort  Memory: 139kB
               Worker 1:  Sort Method: quicksort  Memory: 264kB
               ->  Parallel Bitmap Heap Scan on transactions  (cost=421.53..14994.38 rows=3930 width=638) (actual time=0.223..0.573 rows=3333.33 loops=3)
                     Recheck Cond: ((account_id)::text = 'acc-hot'::text)
                     Heap Blocks: exact=122
                     Buffers: shared hit=282
                     Worker 0:  Heap Blocks: exact=14
                     Worker 1:  Heap Blocks: exact=27
                     ->  Bitmap Index Scan on transactions_account_created_idx  (cost=0.00..419.17 rows=9433 width=0) (actual time=0.547..0.547 rows=10000.00 loops=1)
                           Index Cond: ((account_id)::text = 'acc-hot'::text)
                           Index Searches: 1
                           Buffers: shared hit=79
 Planning Time: 0.040 ms
 Execution Time: 4.702 ms
(24 rows)
```

Reading: the planner did not use ordered index scan here. It reads all 10,000 rows of the account through a bitmap scan on `transactions_account_created_idx`, sorts them (parallel, with Gather Merge) and discards 9,980. The index is used for the `account_id` condition only; the cost grows with the offset.

### 4. Generic plan of query 2 (`plan_cache_mode = force_generic_plan`)

```sql
SET plan_cache_mode = force_generic_plan;
PREPARE q(text, int, bigint) AS
SELECT id, account_id, type, amount, currency, description, status, created_at,
  provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message
FROM transactions WHERE account_id = $1 ORDER BY created_at DESC, id DESC
LIMIT $2 OFFSET $3;
EXPLAIN (ANALYZE, BUFFERS) EXECUTE q('acc-00042', 21, 0);
```

Plan (run 3):

```
                                                                          QUERY PLAN
---------------------------------------------------------------------------------------------------------------------------------------------------------------
 Limit  (cost=40.97..81.51 rows=10 width=638) (actual time=0.005..0.010 rows=21.00 loops=1)
   Buffers: shared hit=24
   ->  Index Scan using transactions_account_created_idx on transactions  (cost=0.42..409.91 rows=101 width=638) (actual time=0.005..0.009 rows=21.00 loops=1)
         Index Cond: ((account_id)::text = $1)
         Index Searches: 1
         Buffers: shared hit=24
 Planning Time: 0.002 ms
 Execution Time: 0.014 ms
(8 rows)
```

Reading: with a bind parameter and a generic plan the planner still uses `transactions_account_created_idx` (`Index Cond: account_id = $1`), no sort, 21 rows read.

## Informational (not part of AC 34)

### 5a. Rare status only (`status = FAILED`, no index on status)

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, account_id, type, amount, currency, description, status, created_at,
  provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message
FROM transactions WHERE status = 'FAILED' ORDER BY created_at DESC, id DESC
LIMIT 21 OFFSET 0;
```

Plan (run 3):

```
                                                                        QUERY PLAN
-----------------------------------------------------------------------------------------------------------------------------------------------------------
 Limit  (cost=0.42..499.27 rows=21 width=638) (actual time=0.041..0.667 rows=21.00 loops=1)
   Buffers: shared hit=3714
   ->  Index Scan using transactions_created_idx on transactions  (cost=0.42..108487.79 rows=4567 width=638) (actual time=0.040..0.665 rows=21.00 loops=1)
         Filter: ((status)::text = 'FAILED'::text)
         Rows Removed by Filter: 3670
         Index Searches: 1
         Buffers: shared hit=3714
 Planning Time: 0.026 ms
 Execution Time: 0.672 ms
(9 rows)
```

Reading: the planner walks `transactions_created_idx` in order and applies `status` as a filter; it read and discarded 3,670 rows to find the first 21 matches. The cost depends on how rare the status is and how it is distributed over time.

### 5b. `accountId` + `status` + `type` on the hot account

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, account_id, type, amount, currency, description, status, created_at,
  provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message
FROM transactions WHERE account_id = 'acc-hot' AND status = 'EXECUTED' AND type = 'CREDIT' ORDER BY created_at DESC, id DESC
LIMIT 21 OFFSET 0;
```

Plan (run 3):

```
                                                                            QUERY PLAN
------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Limit  (cost=0.42..147.82 rows=21 width=638) (actual time=0.006..0.018 rows=21.00 loops=1)
   Buffers: shared hit=51
   ->  Index Scan using transactions_account_created_idx on transactions  (cost=0.42..29780.26 rows=4243 width=638) (actual time=0.005..0.017 rows=21.00 loops=1)
         Index Cond: ((account_id)::text = 'acc-hot'::text)
         Filter: (((status)::text = 'EXECUTED'::text) AND ((type)::text = 'CREDIT'::text))
         Rows Removed by Filter: 26
         Index Searches: 1
         Buffers: shared hit=51
 Planning Time: 0.030 ms
 Execution Time: 0.023 ms
(10 rows)
```

Reading: index scan on `transactions_account_created_idx` for `account_id`; `status` and `type` are filters, 26 rows removed to return 21.

### 6. Unfiltered deep page (OFFSET 500000)

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, account_id, type, amount, currency, description, status, created_at,
  provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message
FROM transactions ORDER BY created_at DESC, id DESC
LIMIT 21 OFFSET 500000;
```

Plan (run 3):

```
                                                                             QUERY PLAN
--------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Limit  (cost=52994.11..52996.33 rows=21 width=638) (actual time=197.599..197.608 rows=21.00 loops=1)
   Buffers: shared hit=496105 read=7076 written=5
   ->  Index Scan using transactions_created_idx on transactions  (cost=0.42..105987.79 rows=1000000 width=638) (actual time=0.014..186.465 rows=500021.00 loops=1)
         Index Searches: 1
         Buffers: shared hit=496105 read=7076 written=5
 Planning Time: 0.056 ms
 Execution Time: 197.620 ms
(7 rows)
```

Reading: ordered index scan on `transactions_created_idx` that produces and discards 500,000 rows before returning 21 (`rows=500021.00` in the scan node). This is the known cost of offset pagination.

## Summary

- Queries 1, 2, 3a and 4 (first pages) show the unfiltered and the `accountId`-filtered queries using `transactions_created_idx` and `transactions_account_created_idx` respectively, with no sort node and 21 rows read, including the generic plan. Query 3b (a deep page of the hot account) still uses `transactions_account_created_idx`, but through a bitmap scan followed by a sort.
- Only the two D11 indexes, the primary key and the idempotency-key unique index exist; none on `status` or `type`.
- Deep pages are expensive: the hot account at offset 9,980 switched to a bitmap scan plus sort of all its rows, and the unfiltered query at offset 500,000 walked 500,021 index entries. Offset pagination is a known limit.
- Not shown: behaviour under concurrency, cold cache, other data distributions, or any production-like hardware. One session on a shared laptop; timings are indicative only.
