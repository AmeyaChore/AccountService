# API Field Reference — Event Gateway & Account Service

Detailed, field-by-field reference for every endpoint, request body, and database entity in both services. For architecture, setup, and design rationale, see the main `README.md`.

---

## Event Gateway

### Controller: `EventController` (`/events`)

#### `POST /events` — Submit a transaction event

**Mandatory request fields** (`EventRequest`):

| Field | Type | Mandatory | Validation rule |
|---|---|---|---|
| `eventId` | String | **Yes** | `@NotBlank` — must not be null or empty |
| `accountId` | String | **Yes** | `@NotBlank` |
| `type` | String | **Yes** | `@NotNull` + `@Pattern(regexp = "CREDIT\|DEBIT")` — only these two literal values accepted |
| `amount` | BigDecimal | **Yes** | `@NotNull` + `@DecimalMin(value = "0.0", inclusive = false)` — must be strictly greater than 0 |
| `currency` | String | **Yes** | `@NotBlank` |
| `eventTimestamp` | Instant (ISO-8601) | **Yes** | `@NotNull` |
| `metadata` | Map<String, Object> | **No** | Optional free-form key/value data, stored as JSON, not validated |

Missing/invalid mandatory fields -> `400 Bad Request` with a per-field message (e.g. "amount: amount must be greater than 0").

**Responses:**

| Status | When |
|---|---|
| `201 Created` | New eventId, successfully forwarded to Account Service |
| `200 OK` | Same eventId + identical payload as a prior submission (idempotent replay) |
| `400 Bad Request` | Validation failure |
| `404 Not Found` | Account Service reports the account doesn't exist |
| `409 Conflict` | Same eventId, but payload differs from the original submission |
| `429 Too Many Requests` | Rate limit exceeded (10 req/sec, shared across all callers) |
| `503 Service Unavailable` | Account Service unreachable/failing - event stored locally regardless |

#### `GET /events/{id}` — Retrieve a single event

**Mandatory path parameter:** `id` (the eventId) - **Yes**, part of the URL itself.

| Status | When |
|---|---|
| `200 OK` | Event found |
| `404 Not Found` | No event exists with this ID |

#### `GET /events?account={accountId}` — List events for an account

**Mandatory query parameter:** `account` - **Yes**. Without it, Spring returns `400 Bad Request` (required @RequestParam).

Returns events ordered chronologically by eventTimestamp. Always `200 OK` (an unknown account returns an empty list, not a 404 - there's no concept of "account must exist" at the Gateway level, since the Gateway doesn't own account identity).

---

### Controller: `AccountController` (`/accounts`) — bonus, not in original spec

#### `GET /accounts/{accountId}/balance`

**Mandatory path parameter:** `accountId` - **Yes**.

| Status | When |
|---|---|
| `200 OK` | Balance returned |
| `404 Not Found` | Account Service reports the account doesn't exist |
| `503 Service Unavailable` | Account Service unreachable |

#### `GET /accounts/{accountId}`

**Mandatory path parameter:** `accountId` - **Yes**.

Same status codes as /balance above. Returns account metadata, current balance, and up to 10 most recent transactions.

---

### Database Entity: `EventEntity` (table `events`)

| Column | Type | Nullable | Notes |
|---|---|---|---|
| `eventId` | String | No (PK) | Primary key - enforces idempotency at the DB layer; a duplicate insert attempt is rejected by the unique constraint |
| `accountId` | String | No | |
| `type` | String | No | Stored as the literal "CREDIT"/"DEBIT" string |
| `amount` | BigDecimal | No | |
| `currency` | String | No | |
| `eventTimestamp` | Instant | No | When the event actually occurred (per the original submission) - used for chronological listing |
| `receivedAt` | Instant | No | When the Gateway itself recorded this row - for debugging arrival order, not used in any business logic |
| `metadataJson` | String (@Lob) | Yes, nullable | Optional metadata, serialized to JSON text |
| `status` | Enum (EventStatus) | No | RECEIVED, FORWARDED, FAILED_DOWNSTREAM, or REJECTED |
| `payloadHash` | int | No | Hash of the original payload's business fields - used to detect a same-eventId-different-payload conflict |

Index: composite on (accountId, eventTimestamp) - supports both the account filter and the chronological sort used by GET /events?account=.

**EventStatus values:**

| Value | Meaning |
|---|---|
| `RECEIVED` | Persisted locally, not yet forwarded |
| `FORWARDED` | Successfully applied by the Account Service |
| `FAILED_DOWNSTREAM` | Account Service was unreachable/failing - safe to retry on resubmission |
| `REJECTED` | Account Service definitively rejected this (e.g. account not found) - not auto-retried on resubmission |

---

## Account Service

### Controller: `AccountController` (`/accounts`)

#### `POST /accounts/{accountId}/transactions` — Apply a transaction

**Mandatory path parameter:** `accountId` - **Yes**.

**Mandatory header:** `Idempotency-Key` - **Yes**. Missing or blank -> `400 Bad Request` (MissingIdempotencyKeyException). This is the value the Gateway sends as the originating eventId.

**Mandatory request fields** (`TransactionRequest`):

| Field | Type | Mandatory | Validation rule |
|---|---|---|---|
| `type` | TransactionType (enum: CREDIT/DEBIT) | **Yes** | `@NotNull` |
| `amount` | BigDecimal | **Yes** | `@NotNull` + `@DecimalMin(value = "0.0", inclusive = false)` |
| `currency` | String | **Yes** | `@NotBlank` |
| `eventTimestamp` | Instant (ISO-8601) | **Yes** | `@NotNull` |

Note: eventId is NOT a body field here - it travels exclusively via the Idempotency-Key header, to avoid having the same value in two places that could drift out of sync.

**Responses:**

| Status | When |
|---|---|
| `201 Created` | New eventId (from the header), transaction applied; account created implicitly if this is its first transaction |
| `200 OK` | Same Idempotency-Key as a prior submission - returns the original, no re-application |
| `400 Bad Request` | Missing Idempotency-Key header, or validation failure on the body |

#### `GET /accounts/{accountId}/balance`

**Mandatory path parameter:** `accountId` - **Yes**.

| Status | When |
|---|---|
| `200 OK` | Balance returned (computed fresh, never read from a stored running total) |
| `404 Not Found` | No account exists with this ID (no transaction has ever been applied to it) |

#### `GET /accounts/{accountId}`

**Mandatory path parameter:** `accountId` - **Yes**.

| Status | When |
|---|---|
| `200 OK` | Account details returned: accountId, createdAt, current balance, and up to 10 most recent transactions (newest first) |
| `404 Not Found` | Account doesn't exist |

---

### Database Entities

#### `AccountEntity` (table `accounts`)

| Column | Type | Nullable | Notes |
|---|---|---|---|
| `accountId` | String | No (PK) | |
| `createdAt` | Instant | No | Set once, on first transaction - never overwritten on subsequent transactions to the same account |

No balance column exists on this entity by design - see "Design decisions" in the main README.

#### `TransactionEntity` (table `transactions`)

| Column | Type | Nullable | Notes |
|---|---|---|---|
| `eventId` | String | No (PK) | The value received via the Idempotency-Key header - primary key gives idempotency for free at the DB layer |
| `accountId` | String | No | |
| `type` | Enum (TransactionType) | No | CREDIT or DEBIT |
| `amount` | BigDecimal(19,4) | No | |
| `currency` | String | No | |
| `transactionTimestamp` | Instant | No | When the transaction actually occurred - never used to reject out-of-order arrivals, only for chronological display |
| `receivedAt` | Instant | No | When the Account Service itself recorded this row - auditing only |

Index: composite on (accountId, transactionTimestamp) - supports both the balance-sum query's equality filter and the recent-transactions query's sort, without a separate in-memory sort step.

---

## Cross-service field mapping

The Gateway's EventRequest and the Account Service's TransactionRequest are deliberately separate classes with no shared dependency - here's how fields map between them when the Gateway forwards a request:

| Gateway (EventRequest) | -> | Account Service (TransactionRequest body / header) |
|---|---|---|
| `eventId` | -> | `Idempotency-Key` header (NOT a body field) |
| `accountId` | -> | URL path variable (/accounts/{accountId}/...) |
| `type` | -> | `type` (body) |
| `amount` | -> | `amount` (body) |
| `currency` | -> | `currency` (body) |
| `eventTimestamp` | -> | `eventTimestamp` (body) |
| `metadata` | -> | (not forwarded - Account Service has no concept of metadata) |