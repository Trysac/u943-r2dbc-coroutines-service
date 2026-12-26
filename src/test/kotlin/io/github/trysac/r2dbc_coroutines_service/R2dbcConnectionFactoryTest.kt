package io.github.trysac.r2dbc_coroutines_service

import io.r2dbc.spi.ConnectionFactories
import io.r2dbc.spi.Parameters
import io.r2dbc.spi.R2dbcType
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

/** [R2dbcConnectionFactory] with the H2 driver, in memory. */
class R2dbcConnectionFactoryTest {
    private val driver = ConnectionFactories.get("r2dbc:h2:mem:///${UUID.randomUUID()};DB_CLOSE_DELAY=-1")

    @Test
    fun `binds parameters and reads rows with their column names and nulls`() =
        withPool { pool ->
            val rows =
                pool.withConnection { db ->
                    db.execute("INSERT INTO notes VALUES ($1, $2)", listOf(1, "first"))
                    db.execute("INSERT INTO notes VALUES ($1, $2)", listOf(2, Parameters.`in`(R2dbcType.VARCHAR)))
                    db.execute("SELECT id, body FROM notes ORDER BY id")
                }

            assertEquals(listOf(mapOf("ID" to 1, "BODY" to "first"), mapOf("ID" to 2, "BODY" to null)), rows)
        }

    @Test
    fun `a failed transaction leaves nothing and a finished one stays`() =
        withPool { pool ->
            assertThrows<IllegalStateException> {
                runBlocking {
                    pool.transaction { db ->
                        db.execute("INSERT INTO notes VALUES (1, 'lost')")
                        error("the handler failed")
                    }
                }
            }
            pool.transaction { db -> db.execute("INSERT INTO notes VALUES (2, 'kept')") }

            assertEquals(listOf(mapOf("ID" to 2)), pool.withConnection { it.execute("SELECT id FROM notes") })
        }

    @Test
    fun `a transaction that hides a failed statement is not committed`() =
        withPool { pool ->
            val refused =
                assertThrows<ServiceException> {
                    runBlocking {
                        pool.transaction { db ->
                            db.execute("INSERT INTO notes VALUES (1, 'lost')")
                            runCatching { db.execute("INSERT INTO missing VALUES (1)") }
                        }
                    }
                }

            assertEquals("transaction_aborted", refused.code)
            assertEquals(emptyList<Any>(), pool.withConnection { it.execute("SELECT id FROM notes") })
        }

    @Test
    fun `a null without type is refused`() =
        withPool { pool ->
            val refused =
                assertThrows<ServiceException> {
                    runBlocking {
                        pool.withConnection { it.execute("INSERT INTO notes VALUES ($1, 'x')", listOf(null)) }
                    }
                }

            assertEquals("invalid_argument", refused.code)
        }

    @Test
    fun `reads no more rows than its limit`() =
        withPool(maxRows = 3) { pool ->
            assertEquals(3, pool.withConnection { it.execute("SELECT x FROM SYSTEM_RANGE(1, 1000)") }.size)
        }

    private fun withPool(
        maxRows: Int = 100,
        test: suspend (CoroutinePool) -> Unit,
    ) = runBlocking {
        val pool = CoroutinePool(R2dbcConnectionFactory(driver, maxRows), maxSize = 2)
        try {
            pool.withConnection { it.execute("CREATE TABLE notes (id INT PRIMARY KEY, body VARCHAR)") }
            test(pool)
        } finally {
            pool.close()
        }
    }
}
