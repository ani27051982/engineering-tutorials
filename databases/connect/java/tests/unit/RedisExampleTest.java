package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.connect.redis.RedisExample;
import com.tutorials.connect.redis.RedisExample.Book;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.JedisPoolConfig;

/**
 * Unit tests for {@link RedisExample} that need no server: key naming, hash conversion, pool
 * configuration and the script texts.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
@SuppressWarnings("deprecation") // JedisPoolConfig, as in the lesson
class RedisExampleTest {

    @Test
    void everyKeySharesThePrefix() {
        assertEquals("t_connect_java:book:123", RedisExample.key("book", "123"));
        assertTrue(RedisExample.key("books", "by_year").startsWith(RedisExample.PREFIX));
    }

    @Test
    void hashesAreStringsAndConvertBack() {
        Book book = RedisExample.BOOKS.get(0);
        Map<String, String> h = book.toHash();
        assertEquals("45.00", h.get("price"));
        assertEquals("2018", h.get("year"));
        assertEquals(book, Book.fromHash(h));
    }

    @Test
    void poolConfigSizesThePool() {
        JedisPoolConfig config = RedisExample.poolConfig(2, Duration.ofMillis(200));
        assertEquals(2, config.getMaxTotal());
        assertEquals(Duration.ofMillis(200), config.getMaxWaitDuration());
        assertTrue(config.getTestOnBorrow());
    }

    @Test
    void urlComesFromTheEnvironment() {
        assertEquals("redis://localhost:6379/0", RedisExample.uri(Map.of()).toString());
        assertEquals("redis://db:6380/1", RedisExample.uri(Map.of("REDIS_URL", "redis://db:6380/1")).toString());
    }

    @Test
    void scriptsTakeInputThroughKeysAndArgvOnly() {
        assertTrue(RedisExample.ADD_UNIQUE.contains("KEYS[1]") && RedisExample.ADD_UNIQUE.contains("ARGV[5]"));
        assertTrue(RedisExample.unsafeScript("Hacker's").contains("'Hacker's'"));
    }
}
