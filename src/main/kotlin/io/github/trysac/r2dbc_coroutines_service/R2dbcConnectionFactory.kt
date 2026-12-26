@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package io.github.trysac.r2dbc_coroutines_service

import io.r2dbc.spi.Connection
import io.r2dbc.spi.Result
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.flatMapConcat
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * [ConnectionFactory] over a real R2DBC driver.
 *
 * ```kotlin
 * val driver = ConnectionFactories.get("r2dbc:postgresql://app@db.example.com/shop")
 * val pool = CoroutinePool(R2dbcConnectionFactory(driver))
 * ```
 *
 * SQL is sent as written, so placeholders are those of the driver (`$1`, `$2` in PostgreSQL).
 * A `null` parameter has no type, and drivers need one: pass `Parameters.`in`(R2dbcType.BIGINT)`.
 *
 * @param driver factory of the driver, not one that already pools.
 * @param maxRows rows read from a query. The rest is not requested, and the pool answers
 *   `too_many_rows` when its own limit is lower than this one.
 * @param statementTimeout time the server gives each statement. It bounds the work of a query whose caller has gone.
 * @param cancelQuery asks the server to stop the running query when the caller is cancelled or runs out of time. R2DBC
 *   has no common call for it; in PostgreSQL it is `{ (it as PostgresqlConnection).cancelRequest() }`.
 */
public class R2dbcConnectionFactory(
    private val driver: io.r2dbc.spi.ConnectionFactory,
    private val maxRows: Int = CoroutinePool.DEFAULT_MAX_ROWS + 1,
    private val statementTimeout: Duration = 30.seconds,
    private val cancelQuery: ((Connection) -> Publisher<Void>)? = null,
) : ConnectionFactory {
    init {
        require(maxRows >= 1) { "maxRows must be at least 1, got $maxRows" }
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun create(): DbConnection {
        val connection = open()
        try {
            connection.setStatementTimeout(statementTimeout.toJavaDuration()).awaitFirstOrNull()
            return R2dbcConnection(connection, maxRows, cancelQuery)
        } catch (t: Throwable) {
            connection.close().subscribe(Ignore)
            throw t
        }
    }

    /** Closes the connection if the caller was cancelled while the driver was opening it. */
    private suspend fun open(): Connection =
        suspendCancellableCoroutine { waiting ->
            driver.create().subscribe(
                object : Subscriber<Connection> {
                    private var delivered = false

                    override fun onSubscribe(subscription: Subscription) {
                        waiting.invokeOnCancellation { if (!delivered) subscription.cancel() }
                        subscription.request(1)
                    }

                    override fun onNext(connection: Connection) {
                        delivered = true
                        waiting.resume(connection) { _, unused, _ -> unused.close().subscribe(Ignore) }
                    }

                    override fun onError(error: Throwable) {
                        waiting.resumeWithException(error)
                    }

                    override fun onComplete() {
                        if (!delivered) waiting.resumeWithException(ServiceException("no_connection"))
                    }
                },
            )
        }

    private object Ignore : Subscriber<Void> {
        override fun onSubscribe(subscription: Subscription) = subscription.request(Long.MAX_VALUE)

        override fun onNext(item: Void) = Unit

        override fun onError(error: Throwable) = Unit

        override fun onComplete() = Unit
    }
}

private class R2dbcConnection(
    private val connection: Connection,
    private val maxRows: Int,
    private val cancelQuery: ((Connection) -> Publisher<Void>)?,
) : DbConnection {
    override suspend fun execute(
        sql: String,
        params: List<Any?>,
    ): List<Map<String, Any?>> {
        val statement = connection.createStatement(sql)
        params.forEachIndexed { index, value ->
            statement.bind(
                index,
                value ?: throw ServiceException(
                    "invalid_argument",
                    "Parameter ${index + 1} is null without a type: use Parameters.in(type)",
                ),
            )
        }
        try {
            return statement
                .execute()
                .asFlow()
                .flatMapConcat { it.rows().asFlow() }
                .take(maxRows)
                .toList()
        } catch (e: CancellationException) {
            stopQuery()
            throw e
        }
    }

    private suspend fun stopQuery() {
        val cancel = cancelQuery ?: return
        withContext(NonCancellable) {
            withTimeoutOrNull(CANCEL_TIMEOUT) { runCatching { cancel(connection).awaitFirstOrNull() } }
        }
    }

    private fun Result.rows() =
        map { row, metadata ->
            metadata.columnMetadatas.withIndex().associate { (index, column) -> column.name to row.get(index) }
        }

    override suspend fun close() {
        connection.close().awaitFirstOrNull()
    }

    private companion object {
        val CANCEL_TIMEOUT = 5.seconds
    }
}
