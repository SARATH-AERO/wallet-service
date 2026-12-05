# Digital Wallet & Double-Entry Ledger Service

A production-grade fintech wallet backend built with **Java 17**, **Spring Boot 4.2**, **MySQL 8.0**, **Flyway**, **Redis**, and **Testcontainers**. It enforces strict double-entry accounting, deterministic deadlock prevention, idempotent API execution with fencing tokens, and automated crash recovery.

---

## Table of Contents
- [System & Modular Monolith Architecture](#system--modular-monolith-architecture)
- [Database Schema & ER Diagram](#database-schema--er-diagram)
- [Key Engineering Decisions (ADRs)](#key-engineering-decisions-adrs)
- [Quickstart (Docker Compose)](#quickstart-docker-compose)
- [End-to-End API Walkthrough (`curl`)](#end-to-end-api-walkthrough-curl)
- [Running Tests & Invariant Audits](#running-tests--invariant-audits)

---

## System & Modular Monolith Architecture

The codebase is structured as a **strict modular monolith** under `com.fintech.walletservice`. Each domain module encapsulates its entities, repositories, and services inside an `internal` package and exposes cross-module capabilities **exclusively through public `*Facade` interfaces**.

```mermaid
flowchart TB
    Client([REST Clients / Payment Gateway]) --> Security[Spring Security JWT & Webhook Secret Filter]
    Security --> Controllers

    subgraph ModularMonolith [wallet-service Modular Monolith]
        Controllers[API Controllers<br/>Auth, Wallet, Transaction, Transfer,<br/>MerchantPayment, Webhook, Admin]

        Controllers --> UserMod
        Controllers --> WalletMod
        Controllers --> TxnMod
        Controllers --> MerchantMod

        subgraph UserMod [user module]
            UserFacade[[UserFacade]]
            UserInternal[AuthService, UserService,<br/>User, Role]
        end

        subgraph WalletMod [wallet module]
            WalletFacade[[WalletFacade]]
            WalletInternal[WalletService, Wallet,<br/>WalletCacheEvictionListener]
        end

        subgraph TxnMod [transaction module]
            TxnInternal[TransferService, AddMoneyService,<br/>WithdrawalService, MerchantPaymentService,<br/>TransactionReconciliationJob]
        end

        subgraph MerchantMod [merchant module]
            MerchantFacade[[MerchantFacade]]
            MerchantInternal[MerchantService, Merchant]
        end

        subgraph LedgerMod [ledger module]
            LedgerFacade[[LedgerFacade]]
            LedgerInternal[LedgerService, LedgerEntry]
        end

        subgraph IdemMod [idempotency module]
            IdemFacade[[IdempotencyFacade]]
            IdemInternal[IdempotencyService, IdempotencyKey,<br/>IdempotencyCleanupJob]
        end

        TxnInternal --> UserFacade
        TxnInternal --> WalletFacade
        TxnInternal --> MerchantFacade
        TxnInternal --> LedgerFacade
        TxnInternal --> IdemFacade
        MerchantInternal --> UserFacade
        MerchantInternal --> WalletFacade
        UserInternal --> WalletFacade
    end

    WalletInternal -. AFTER_COMMIT .-> Redis[(Redis 7 Cache)]
    ModularMonolith --> MySQL[(MySQL 8.0<br/>InnoDB + Flyway)]
    TxnInternal --> Gateway([Simulated Payment Gateway])
```

### Module Boundaries

| Module | Public Contract | Responsibility |
| :--- | :--- | :--- |
| **`user`** | `UserFacade` | Registration, HS256 JWT issuance, RBAC (`ROLE_USER`, `ROLE_MERCHANT`, `ROLE_ADMIN`, `ROLE_SYSTEM`), account status checks. |
| **`wallet`** | `WalletFacade` | Multi-currency balances (`DECIMAL(19,4)`), `blocked_amount` fund reservations, deadlock-ordered transfers, Redis caching. |
| **`transaction`** | *(Entry-point services)* | P2P transfers, Add-Money deposits, Withdrawals, Merchant checkout, partial refunds, admin reversals, reconciliation job. |
| **`ledger`** | `LedgerFacade` | Append-only double-entry bookkeeping (`1 DEBIT + 1 CREDIT` per settled money movement). |
| **`merchant`** | `MerchantFacade` | Merchant onboarding, `ACTIVE`/`SUSPENDED`/`CLOSED` lifecycle, active merchant wallet resolution. |
| **`idempotency`** | `IdempotencyFacade` | SHA-256 request payload hashing, `IN_PROGRESS`/`COMPLETED`/`FAILED` deduplication, 30s lease reclaim with UUID fencing tokens. |

---

## Database Schema & ER Diagram

Financial state is strictly separated across three core tables:
1. **`transactions`** — Tracks the mutable lifecycle (`INITIATED` → `PENDING` → `SUCCESS` / `FAILED` / `REVERSED`), gateway references, parent linkage (`parent_transaction_id`), and cumulative `refunded_amount`.
2. **`ledger_entries`** — Immutable, append-only double-entry rows (`updatable = false`). Enforces `uk_ledger_txn_wallet_type (transaction_id, wallet_id, entry_type)` so a transaction can never double-post a debit or credit.
3. **`idempotency_keys`** — Deduplicates client retries scoped by `(user_id, idempotency_key)` with a `lock_token` fencing token.

```mermaid
erDiagram
    USERS ||--o{ WALLETS : owns
    USERS ||--o| MERCHANTS : operates
    USERS ||--o{ IDEMPOTENCY_KEYS : submits
    WALLETS ||--o{ TRANSACTIONS : "source_wallet_id"
    WALLETS ||--o{ TRANSACTIONS : "destination_wallet_id"
    TRANSACTIONS ||--o{ TRANSACTIONS : "parent_transaction_id (REFUND/REVERSAL)"
    TRANSACTIONS ||--o{ LEDGER_ENTRIES : records
    WALLETS ||--o{ LEDGER_ENTRIES : affects

    USERS {
        bigint id PK
        varchar email UK
        varchar mobile_number UK
        varchar status "ACTIVE|BLOCKED|CLOSED|SYSTEM"
    }

    WALLETS {
        bigint id PK
        bigint user_id FK
        char currency "ISO-4217 (INR)"
        decimal balance "DECIMAL(19,4) >= blocked_amount"
        decimal blocked_amount "DECIMAL(19,4) >= 0"
        varchar status "ACTIVE|FROZEN|CLOSED"
        bigint version "Optimistic lock"
    }

    TRANSACTIONS {
        bigint id PK
        varchar reference_id UK
        bigint initiated_by_user_id FK
        varchar idempotency_key
        varchar type "P2P_TRANSFER|ADD_MONEY|WITHDRAWAL|MERCHANT_PAYMENT|REFUND|REVERSAL"
        bigint source_wallet_id FK
        bigint destination_wallet_id FK
        bigint parent_transaction_id FK
        decimal amount "DECIMAL(19,4)"
        decimal refunded_amount "0 <= refunded <= amount"
        varchar status "INITIATED|PENDING|SUCCESS|FAILED|REVERSED"
        varchar external_gateway_ref UK
    }

    LEDGER_ENTRIES {
        bigint id PK
        bigint transaction_id FK
        bigint wallet_id FK
        varchar entry_type "DEBIT|CREDIT"
        decimal amount "DECIMAL(19,4)"
        decimal balance_after "DECIMAL(19,4)"
        char currency
        timestamp created_at
    }

    IDEMPOTENCY_KEYS {
        bigint user_id PK,FK
        varchar idempotency_key PK
        char request_hash "SHA-256"
        char lock_token "UUID fencing token"
        varchar status "IN_PROGRESS|COMPLETED|FAILED"
        smallint response_code
        json response_body
        timestamp expires_at
    }
```

---

## Key Engineering Decisions (ADRs)

### 1. Deterministic Ascending `SELECT ... FOR UPDATE` + `@Version`
* **Problem:** Concurrent P2P transfers in opposite directions (`Alice → Bob` and `Bob → Alice`) can deadlock if Row A locks Alice then waits for Bob while Row B locks Bob then waits for Alice.
* **Decision:** `WalletRepository` always locks participating wallets in **strictly ascending primary-key order** (`ORDER BY w.id ASC` with `jakarta.persistence.lock.timeout = 3000ms`), backed by `@Version` optimistic locking and database-level `CHECK` constraints (`balance >= blocked_amount`, `balance >= 0`).
* **Result:** Cyclic lock wait graphs are structurally impossible, and lock timeouts fail fast with HTTP `409 Conflict` instead of stalling threads.

### 2. `TransactionTemplate` Boundary Split Around External Gateway Calls
* **Problem:** Holding a `@Transactional` database connection open while calling an external payment gateway (deposits/withdrawals) exhausts the HikariCP connection pool under network latency or timeouts.
* **Decision:** `AddMoneyService` and `WithdrawalService` split execution into three explicit phases using `TransactionTemplate`:
    * **Step A (Short DB Tx):** Validate user/wallet, reserve `blocked_amount` (for withdrawals), and persist the `INITIATED` transaction.
    * **Step B (No DB Tx):** Call `SimulatedPaymentGatewayClient` outside any open DB transaction.
    * **Step C (Short DB Tx):** Re-lock the transaction row (`FOR UPDATE`), transition to `PENDING` (or `FAILED` + release funds on synchronous rejection), and finalize the idempotency record inside the same commit.
* **Result:** Database connections are held for milliseconds rather than seconds, while `uk_transactions_user_idem` guarantees crash recovery never double-reserves funds.

### 3. `AFTER_COMMIT` + Fail-Open Redis Cache Eviction
* **Problem:** Evicting Redis cache keys mid-transaction causes stale reads if a concurrent reader repopulates Redis before the DB transaction commits—or evicts valid cache entries if the transaction rolls back. Meanwhile, a Redis outage should never take down core payment APIs.
* **Decision:** `WalletService` publishes a `WalletBalanceChangedEvent`, which `WalletCacheEvictionListener` handles via `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)`. `RedisCacheConfig` registers a custom fail-open `CacheErrorHandler` that logs warnings and transparently falls back to MySQL on Redis errors.
* **Result:** Zero stale cache entries on rollback and 100% API availability even if Redis goes down.

### 4. ShedLock + State-Machine Reconciliation for Crash Recovery
* **Problem:** If a gateway call times out in Step B or a webhook is lost, a transaction remains stuck in `INITIATED` or `PENDING` (with user funds still reserved in `blocked_amount` for withdrawals).