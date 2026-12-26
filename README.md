# r2dbc-coroutines-service

Coroutine data-access layer with a bounded suspending connection pool, cancellation-safe transactions, per-call timeouts and a guard that fails blocking calls on event-loop threads.

## Problem

Reactive services written with coroutines and R2DBC stall when one handler makes a blocking call on the event loop, and leak connections when a cancelled request leaves a transaction open. These bugs pass ordinary unit tests and appear only under load. This library provides a suspending connection pool, transactions that always commit or roll back, timeouts, and a guard that turns a blocking call on an event-loop thread into an immediate, testable failure.

## Usage

```kotlin
import io.github.trysac.r2dbc_coroutines_service.*
import io.r2dbc.postgresql.api.PostgresqlConnection
import io.r2dbc.spi.ConnectionFactories

val driver = ConnectionFactories.get("r2dbc:postgresql://app@localhost/shop")
val pool =
    CoroutinePool(
        R2dbcConnectionFactory(driver, cancelQuery = { (it as PostgresqlConnection).cancelRequest() }),
        maxSize = 4,
    )

val id =
    pool.transaction { db ->
        db.execute("INSERT INTO orders (customer_id, amount_cents) VALUES ($1, $2) RETURNING id", listOf("ana", 2500L))
    }.single()["id"]
```

Add the driver of your database, such as `org.postgresql:r2dbc-postgresql`. Give the library the driver itself, not a
factory that already pools.

## Public API Summary

- **`R2dbcConnectionFactory`**: Connections of any R2DBC driver, with `statementTimeout` (default 30s) and an optional `cancelQuery`.
- **`CoroutinePool`**: Bounded pool with `maxSize` (default 10), `acquireTimeout` (default 5s), `queryTimeout` (default 30s), and `maxRows` (default 10,000).
- **`transaction`**: Extension function for atomic operations.
- **`EventLoopGuard`**: Registry for non-blocking event-loop threads; `blocking { }` enforces safe execution.
- **`OrderService`**: Example service for PostgreSQL; `OrderService.SCHEMA` creates its table.
- **Errors**: `ServiceException` with codes: `blocking_on_event_loop`, `sql_too_long`, `too_many_rows`, `query_timeout`, `pool_closed`, `acquire_timeout`, `transaction_aborted`, `no_connection`, `invalid_argument`.

## Limits

- R2DBC has no common way to stop a running query. Without `cancelQuery`, the server goes on until `statementTimeout` after the caller has left.
- Rows are returned as a list, not as a stream.
- A `null` parameter needs its type: `Parameters.`in`(R2dbcType.BIGINT)`.
- Tested with the drivers of H2 and PostgreSQL 17. Its performance has not been measured.

## Why not r2dbc-pool?

Unlike standard R2DBC pooling, this library provides explicit cancellation semantics, strict blocking-call enforcement on event-loop threads, and deterministic testing capabilities on virtual time.

## Security

See [docs/SECURITY.md](docs/SECURITY.md) for the threat model and resource limits.
