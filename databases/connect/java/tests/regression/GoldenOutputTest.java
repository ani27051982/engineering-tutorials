package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.connect.mongodb.MongoDbExample;
import com.tutorials.connect.redis.RedisExample;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import support.Dbs;
import support.Golden;

/**
 * Regression suite: every demo's printed walkthrough must match its golden file
 * ({@code databases/tests/regression/golden/connect-java-<db>.txt}), two runs must print the same
 * text, and named tests guard the mistakes that are easiest to reintroduce.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@SuppressWarnings("deprecation") // JedisPool, as in the lesson
class GoldenOutputTest {

    @Test
    void mongodbDemoIsUnchanged() {
        Dbs.require("mongodb");
        Golden.assertMatches("connect-java-mongodb", Golden.capture(MongoDbExample::demo));
    }

    @Test
    void redisDemoIsUnchanged() {
        Dbs.require("redis");
        Golden.assertMatches("connect-java-redis", Golden.capture(RedisExample::demo));
    }

    @Test
    void mongodbDemoIsRepeatable() {
        Dbs.require("mongodb");
        assertEquals(Golden.capture(MongoDbExample::demo), Golden.capture(MongoDbExample::demo));
    }

    @Test
    void redisDemoIsRepeatable() {
        Dbs.require("redis");
        assertEquals(Golden.capture(RedisExample::demo), Golden.capture(RedisExample::demo));
    }

    /** Bug guarded: someone "simplifies" byTitle into Document.parse of a string; the injection must find nothing. */
    @Test
    void typedFiltersNeverRegressToJsonText() {
        Dbs.require("mongodb");
        String out = Golden.capture(MongoDbExample::demo);
        assertTrue(out.contains("-> 0 books"), out);
        assertTrue(out.contains("-> 4 books: every book leaked"), out);
    }

    /** Bug guarded: storing price as double would print 41.0 after $inc instead of the exact 41.00. */
    @Test
    void pricesStayExactDecimals() {
        Dbs.require("mongodb");
        assertTrue(Golden.capture(MongoDbExample::demo).contains("modified 1, now 41.00"));
    }

    /** Bug guarded: a borrowed Jedis that is not closed leaks; after the demo the pool must be empty of borrowers. */
    @Test
    void borrowedConnectionsAreReturned() {
        Dbs.require("redis");
        try (JedisPool pool = RedisExample.pool(2, Duration.ofMillis(100))) {
            for (int i = 0; i < 3; i++) {
                RedisExample.exhaust(pool, 2);
            }
            assertEquals(0, pool.getNumActive());
        }
    }

    /** Bug guarded: replacing the SCAN-and-delete reset with FLUSHDB would wipe other lessons' keys. */
    @Test
    void resetNeverFlushesTheSharedServer() {
        Dbs.require("redis");
        try (JedisPool pool = RedisExample.pool(2, Duration.ofSeconds(1)); Jedis jedis = pool.getResource()) {
            jedis.set("t_connect_java_guard", "keep");
            try {
                RedisExample.demo(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
                assertEquals("keep", jedis.get("t_connect_java_guard"));
            } finally {
                jedis.del("t_connect_java_guard");
            }
        }
    }
}
