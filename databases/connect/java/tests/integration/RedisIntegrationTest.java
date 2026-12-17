package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.connect.redis.RedisExample;
import com.tutorials.connect.redis.RedisExample.Book;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.RedisClient;
import support.Dbs;

/**
 * Integration tests for {@link RedisExample} against the Redis server from docker-compose.yml
 * (skipped unless DBS contains redis). Each test starts with no {@code t_connect_java:} keys.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SuppressWarnings("deprecation") // JedisPool, as in the lesson
class RedisIntegrationTest {

    private JedisPool pool;

    @BeforeEach
    void open() {
        Dbs.require("redis");
        pool = RedisExample.pool(4, Duration.ofSeconds(2));
        try (Jedis jedis = pool.getResource()) {
            RedisExample.reset(jedis);
            for (Book b : RedisExample.BOOKS) {
                RedisExample.addBook(jedis, b);
            }
        }
    }

    @AfterEach
    void close() {
        if (pool != null) {
            try (Jedis jedis = pool.getResource()) {
                RedisExample.reset(jedis);
            }
            pool.close();
        }
    }

    @Test
    void resetDeletesOnlyThePrefix() {
        try (Jedis jedis = pool.getResource()) {
            jedis.set("t_connect_java_guard", "keep"); // same letters, no ':' so outside the namespace
            try {
                assertEquals(5, RedisExample.reset(jedis)); // 4 book hashes and the index, never the guard key
            } finally {
                assertEquals("keep", jedis.get("t_connect_java_guard"));
                jedis.del("t_connect_java_guard");
            }
        }
    }

    @Test
    void theScriptRefusesADuplicateAndKeepsTheIndexInStep() {
        try (Jedis jedis = pool.getResource()) {
            assertThrows(RedisExample.DuplicateBookException.class, () -> RedisExample.addBook(jedis, RedisExample.BOOKS.get(0)));
            assertEquals(4, RedisExample.countBooks(jedis));
            assertEquals(List.of(2012, 2017, 2018, 2022), RedisExample.booksByYear(jedis).stream().map(Book::year).toList());
            assertEquals(RedisExample.BOOKS.get(1), RedisExample.getBook(jedis, RedisExample.BOOKS.get(1).isbn()));
        }
    }

    @Test
    void argumentsAreBinarySafe() {
        try (Jedis jedis = pool.getResource()) {
            assertTrue(RedisExample.roundTrip(jedis, RedisExample.NASTY));
            assertFalse(jedis.exists("FLUSHALL"));
        }
    }

    @Test
    void execHasNoRollbackAndWatchDetectsAConcurrentWrite() {
        try (Jedis jedis = pool.getResource()) {
            assertEquals(List.of("ERR hash value is not an integer", "44.00"), RedisExample.noRollback(jedis));
            assertEquals(new BigDecimal("61.00"), RedisExample.raisePrice(jedis, RedisExample.BOOKS.get(3).isbn(), new BigDecimal("1.01")));
        }
        assertEquals("exec() returned null, price stays 1.00", RedisExample.watchConflict(pool, RedisExample.BOOKS.get(2).isbn()));
    }

    @Test
    void aFullPoolFailsAfterMaxWaitAndRecovers() {
        try (JedisPool small = RedisExample.pool(2, Duration.ofMillis(100))) {
            assertTrue(RedisExample.exhaust(small, 2).startsWith("JedisException: Could not get a resource from the pool"));
            assertEquals(0, small.getNumActive());
            try (Jedis jedis = small.getResource()) {
                assertEquals("PONG", jedis.ping());
            }
        }
    }

    @Test
    void redisClientNeedsNoBorrowing() {
        try (RedisClient client = RedisExample.redisClient(2)) {
            assertEquals(4, client.zcard(RedisExample.key("books", "by_year")));
        }
    }
}
