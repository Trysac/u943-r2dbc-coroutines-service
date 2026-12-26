package io.github.trysac.r2dbc_coroutines_service

import io.r2dbc.postgresql.api.PostgresqlConnection
import io.r2dbc.spi.ConnectionFactories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Runs only when `R2DBC_TEST_URL` names a PostgreSQL that can be written to. */
@EnabledIfEnvironmentVariable(named = "R2DBC_TEST_URL", matches = "r2dbc:postgresql:.+")
class PostgresTest {
    @Test
    fun `orders keep the identifiers of the database under concurrency`() =
        withPool { pool ->
            val service = OrderService(pool)
            val ids =
                (1..200)
                    .map { n -> async(Dispatchers.Default) { service.create("customer-${n % 2}", n.toLong()) } }
                    .awaitAll()

            assertEquals(200, ids.toSet().size)
            val stored = service.listByCustomer("customer-0") + service.listByCustomer("customer-1")
            assertEquals(ids.toSet(), stored.map { it.id }.toSet())
            assertTrue(pool.createdCount() <= POOL_SIZE)
        }

    @Test
    fun `a cancelled query stops in the server and its connection is not reused`() =
        withPool { pool ->
            val job = launch(Dispatchers.Default) { pool.withConnection { it.execute("SELECT pg_sleep(60)") } }
            await { sleeping(pool) == 1L }

            job.cancelAndJoin()

            await { sleeping(pool) == 0L }
            assertEquals(1, pool.idleCount())
        }

    @Test
    fun `a query over its time ends with query_timeout and stops in the server`() =
        withPool { pool ->
            val slow = CoroutinePool(postgres(), queryTimeout = 300.milliseconds)

            val refused =
                assertThrows<ServiceException> {
                    runBlocking { slow.withConnection { it.execute("SELECT pg_sleep(60)") } }
                }

            assertEquals("query_timeout", refused.code)
            await { sleeping(pool) == 0L }
            assertEquals(1L, slow.withConnection { it.execute("SELECT 1::bigint AS one") }.single()["one"])
            slow.close()
        }

    @Test
    fun `a transaction that hides a failed statement is not committed`() =
        withPool { pool ->
            val refused =
                assertThrows<ServiceException> {
                    runBlocking {
                        pool.transaction { db ->
                            db.execute("INSERT INTO orders (customer_id, amount_cents) VALUES ('a', 1)")
                            runCatching { db.execute("INSERT INTO missing VALUES (1)") }
                        }
                    }
                }

            assertEquals("transaction_aborted", refused.code)
            assertEquals(emptyList<Order>(), OrderService(pool).listByCustomer("a"))
        }

    @Test
    fun `without a way to cancel, the server stops the query at its own limit`() =
        withPool { pool ->
            val factory = R2dbcConnectionFactory(driver, statementTimeout = 1.seconds)
            val slow = CoroutinePool(factory, queryTimeout = 200.milliseconds)

            assertThrows<ServiceException> {
                runBlocking { slow.withConnection { it.execute("SELECT pg_sleep(60)") } }
            }

            await { sleeping(pool) == 0L }
            slow.close()
        }

    private fun postgres() =
        R2dbcConnectionFactory(driver, cancelQuery = { (it as PostgresqlConnection).cancelRequest() })

    private suspend fun sleeping(pool: CoroutinePool): Any? =
        pool
            .withConnection {
                it.execute(
                    "SELECT count(*) AS n FROM pg_stat_activity " +
                        "WHERE state = 'active' AND query LIKE 'SELECT pg_sleep%'",
                )
            }.single()["n"]

    private suspend fun await(condition: suspend () -> Boolean) =
        withTimeout(10.seconds) {
            while (!condition()) {
                delay(20.milliseconds)
            }
        }

    private fun withPool(test: suspend kotlinx.coroutines.CoroutineScope.(CoroutinePool) -> Unit) =
        runBlocking {
            val pool = CoroutinePool(postgres(), maxSize = POOL_SIZE)
            pool.withConnection {
                it.execute("DROP TABLE IF EXISTS orders")
                it.execute(OrderService.SCHEMA)
            }
            test(pool)
            pool.close()
        }

    private companion object {
        const val POOL_SIZE = 4
        val driver by lazy { ConnectionFactories.get(System.getenv("R2DBC_TEST_URL")) }
    }
}
