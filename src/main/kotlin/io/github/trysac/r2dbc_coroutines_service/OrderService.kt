package io.github.trysac.r2dbc_coroutines_service

/**
 * Immutable domain record representing a customer order.
 *
 * @property id unique numeric identifier of the order.
 * @property customerId normalized identifier of the customer who placed the order.
 * @property amountCents positive order total in cents.
 */
public data class Order(
    public val id: Long,
    public val customerId: String,
    public val amountCents: Long,
)

/**
 * Example coroutine service for PostgreSQL, backed by [CoroutinePool] and transactional queries.
 *
 * Demonstrates safe non-blocking execution suitable for event-loop dispatchers.
 *
 * @param pool the [CoroutinePool] managing database connections.
 */
public class OrderService(
    private val pool: CoroutinePool,
) {
    /**
     * Creates a new order for [customerId] with [amountCents] inside a transaction
     * and returns its generated order ID.
     *
     * @param customerId non-blank customer identifier.
     * @param amountCents non-negative amount in cents.
     * @return the newly created order identifier.
     * @throws BlankInputException if [customerId] is blank.
     * @throws ServiceException if [amountCents] is negative or a database error occurs.
     */
    public suspend fun create(
        customerId: String,
        amountCents: Long,
    ): Long {
        val normalizedCustomer = Text.normalize(customerId)
        if (amountCents < 0L) {
            throw ServiceException("invalid_argument", "amountCents must be non-negative")
        }
        return pool.transaction { conn ->
            val rows =
                conn.execute(
                    "INSERT INTO orders (customer_id, amount_cents) VALUES ($1, $2) RETURNING id",
                    listOf(normalizedCustomer, amountCents),
                )
            rows.single().long("id")
        }
    }

    /**
     * Lists all orders belonging to [customerId].
     *
     * @param customerId non-blank customer identifier.
     * @return the list of matching [Order] instances.
     * @throws BlankInputException if [customerId] is blank.
     */
    public suspend fun listByCustomer(customerId: String): List<Order> {
        val normalizedCustomer = Text.normalize(customerId)
        return pool.withConnection { conn ->
            val rows =
                conn.execute(
                    "SELECT id, customer_id, amount_cents FROM orders WHERE customer_id = $1 ORDER BY id",
                    listOf(normalizedCustomer),
                )
            rows.map { row ->
                Order(
                    id = row.long("id"),
                    customerId = row.getValue("customer_id") as String,
                    amountCents = row.long("amount_cents"),
                )
            }
        }
    }

    private fun Map<String, Any?>.long(column: String): Long = (getValue(column) as Number).toLong()

    /** Table that the service expects. */
    public companion object {
        /** PostgreSQL statement that creates the table. */
        public const val SCHEMA: String =
            "CREATE TABLE orders (id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, " +
                "customer_id TEXT NOT NULL, amount_cents BIGINT NOT NULL CHECK (amount_cents >= 0))"
    }
}
