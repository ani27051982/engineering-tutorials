package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import com.tutorials.jdbc.errors.ErrorHandlingExample;
import com.tutorials.jdbc.pooling.PoolingExample;
import com.tutorials.jdbc.transactions.TransactionsExample;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration: many threads move stock at the same time through a pool. Each move is one
 * transaction (lesson 4) wrapped in the retry loop (lesson 10), so however the database
 * interleaves them, no copy is lost or created.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@Tag("database")
class ConcurrentStockIntegrationTest {

    /**
     * 40 concurrent one-copy moves in both directions keep the total stock constant. Opposite
     * moves are the textbook deadlock; moveStock avoids it by locking rows in ISBN order.
     */
    @Test
    void concurrentMovesConserveStock() throws Exception {
        Databases db = Databases.current();
        try (Connection conn = db.connect()) {
            Books.reset(conn, db);
        }
        AtomicInteger forwardDone = new AtomicInteger();
        AtomicInteger backDone = new AtomicInteger();
        try (HikariDataSource pool = new HikariDataSource(PoolingExample.config(db, 4, 30_000, 0))) {
            ExecutorService executor = Executors.newFixedThreadPool(8);
            try {
                runMoves(pool, executor, forwardDone, backDone);
            } finally {
                // Never close the pool under a running transaction: it would leave an open
                // transaction (and its row locks) on the server until the socket dies.
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(60, TimeUnit.SECONDS), "moves still running");
            }
            try (Connection conn = pool.getConnection()) {
                int a = Books.stock(conn, Books.EFFECTIVE_JAVA);
                int b = Books.stock(conn, Books.CLEAN_CODE);
                assertEquals(17, a + b, "stock created or lost");
                assertEquals(10 - forwardDone.get() + backDone.get(), a);
                assertTrue(a >= 0 && b >= 0);
            }
        }
    }

    private static void runMoves(HikariDataSource pool, ExecutorService executor, AtomicInteger forwardDone, AtomicInteger backDone)
            throws InterruptedException {
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            // Alternate directions: Effective Java (10) -> Clean Code (7) and back.
            boolean forward = i % 2 == 0;
            futures.add(executor.submit(() -> {
                try (Connection conn = pool.getConnection()) {
                    ErrorHandlingExample.withRetry(5, attempt -> {
                        TransactionsExample.moveStock(conn,
                                forward ? Books.EFFECTIVE_JAVA : Books.CLEAN_CODE,
                                forward ? Books.CLEAN_CODE : Books.EFFECTIVE_JAVA, 1);
                        return null;
                    }, new ArrayList<>());
                    (forward ? forwardDone : backDone).incrementAndGet();
                }
                return null;
            }));
        }
        for (Future<?> f : futures) {
            try {
                f.get();
            } catch (ExecutionException e) {
                // The only acceptable failure: that book ran out of stock (rolled back).
                assertEquals("22003", ((SQLException) e.getCause()).getSQLState(), e.getCause().toString());
            }
        }
    }
}
