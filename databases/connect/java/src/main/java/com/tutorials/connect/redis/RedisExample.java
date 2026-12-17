package com.tutorials.connect.redis;

import java.io.PrintStream;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.Pipeline;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.Response;
import redis.clients.jedis.Transaction;
import redis.clients.jedis.exceptions.JedisDataException;
import redis.clients.jedis.exceptions.JedisException;
import redis.clients.jedis.params.ScanParams;
import redis.clients.jedis.resps.ScanResult;

/**
 * Connecting a Java application to Redis with Jedis and {@link JedisPool}.
 *
 * <p>What this lesson teaches, in the order an application needs it:
 * <ol>
 *   <li>the URL from an environment variable and a {@link JedisPool} sized with
 *       {@link JedisPoolConfig}; every {@link Jedis} borrowed in try-with-resources, because
 *       {@code close()} on a pooled Jedis RETURNS it to the pool;</li>
 *   <li>why Redis commands need no escaping (arguments are length-prefixed), and where injection
 *       still exists: Lua script text. Pass input through KEYS and ARGV instead;</li>
 *   <li>hashes into a record: every field comes back as a String, so the types live in your code;</li>
 *   <li>transactions: MULTI/EXEC ({@link Transaction}, no rollback!) and WATCH for optimistic
 *       check-and-set (exec() returns null when a watched key changed);</li>
 *   <li>"unique violation": Redis has no constraints. Enforce uniqueness with an atomic script, and
 *       recognise server errors ({@link JedisDataException}, for example WRONGTYPE);</li>
 *   <li>pool exhaustion, and {@link RedisClient}, the pooled client Jedis 7 introduced to replace
 *       borrowing from JedisPool by hand.</li>
 * </ol>
 *
 * <p>Gotchas worth remembering:
 * <ul>
 *   <li>A {@code Jedis} object is ONE connection and is not thread-safe. Share the pool, never a Jedis.</li>
 *   <li>Forgetting to close a borrowed Jedis leaks it: after maxTotal leaks every getResource()
 *       waits maxWait and then fails.</li>
 *   <li>JedisPool is deprecated since Jedis 7 in favour of RedisClient (a UnifiedJedis that borrows
 *       and returns a connection per command for you). Most existing code still uses JedisPool,
 *       which is why it is taught first; new code can start with RedisClient.</li>
 * </ul>
 *
 * <p>Keys live under the prefix {@code t_connect_java:}; only those are deleted (SCAN, never
 * FLUSHALL: the server is shared).
 *
 * <p>Run it (from databases/connect/java, Redis running): {@code make run DEMO=com.tutorials.connect.redis.RedisExample},
 * or {@code REDIS_URL=redis://:secret@host:6379/0 make run DEMO=...}.
 *
 * @author Animesh Kumar Dubey
 */
@SuppressWarnings("deprecation") // JedisPool: taught on purpose, see the class comment
public final class RedisExample {

    public static final String PREFIX = "t_connect_java:";
    public static final String DEFAULT_URL = "redis://localhost:6379/0";

    /** One book. Redis stores it as a hash of strings; {@link #toHash()} and {@link #fromHash} convert. */
    public record Book(String isbn, String title, String author, int year, BigDecimal price) {

        public Map<String, String> toHash() {
            Map<String, String> h = new LinkedHashMap<>();
            h.put("isbn", isbn);
            h.put("title", title);
            h.put("author", author);
            h.put("year", Integer.toString(year));
            h.put("price", price.toPlainString());
            return h;
        }

        /** Every field arrives as a String: parse each one into its real type. */
        public static Book fromHash(Map<String, String> h) {
            return new Book(h.get("isbn"), h.get("title"), h.get("author"), Integer.parseInt(h.get("year")), new BigDecimal(h.get("price")));
        }
    }

    public static final List<Book> BOOKS = List.of(
            new Book("9780134685991", "Effective Java", "Joshua Bloch", 2018, new BigDecimal("45.00")),
            new Book("9781449373320", "Designing Data-Intensive Applications", "Martin Kleppmann", 2017, new BigDecimal("39.99")),
            new Book("9780321842688", "Hacker's Delight", "Henry S. Warren", 2012, new BigDecimal("49.99")),
            new Book("9781492056355", "Fluent Python", "Luciano Ramalho", 2022, new BigDecimal("59.99")));
    public static final Book REFACTORING = new Book("9780134757599", "Refactoring", "Martin Fowler", 2018, new BigDecimal("47.99"));
    public static final Book CLEAN_CODE = new Book("9780132350884", "Clean Code", "Robert C. Martin", 2008, new BigDecimal("37.49"));

    /** Text that would break a hand-built protocol line or a script: quotes, CRLF and a fake command. */
    public static final String NASTY = "x' OR '1'='1\r\n*1\r\n$8\r\nFLUSHALL\r\n";

    /**
     * Atomic "insert if absent": the check and the writes run as one step on the server. Input
     * arrives ONLY through KEYS and ARGV, so the text never changes and the server caches it once.
     */
    public static final String ADD_UNIQUE = """
            if redis.call('EXISTS', KEYS[1]) == 1 then
              return 0
            end
            redis.call('HSET', KEYS[1], 'isbn', ARGV[1], 'title', ARGV[2], 'author', ARGV[3], 'year', ARGV[4], 'price', ARGV[5])
            redis.call('ZADD', KEYS[2], ARGV[4], ARGV[1])
            return 1
            """;

    /** Our own "unique violation": Redis has no constraints, the script reports it. */
    public static final class DuplicateBookException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public DuplicateBookException(String isbn) {
            super(isbn);
        }
    }

    private RedisExample() {
    }

    // ---------------------------------------------------------------------------------------------
    // 1. Settings and the pool
    // ---------------------------------------------------------------------------------------------

    public static URI uri(Map<String, String> env) {
        return URI.create(env.getOrDefault("REDIS_URL", DEFAULT_URL));
    }

    /**
     * maxTotal: connections at most. maxWait: how long getResource() blocks when all are borrowed.
     * testOnBorrow: PING before lending, so a connection the server closed is never handed out.
     */
    public static JedisPoolConfig poolConfig(int maxTotal, Duration maxWait) {
        JedisPoolConfig config = new JedisPoolConfig();
        config.setMaxTotal(maxTotal);
        config.setMaxIdle(maxTotal);
        config.setMinIdle(0);
        config.setMaxWait(maxWait);
        config.setTestOnBorrow(true);
        config.setJmxEnabled(false); // no MBean per pool (tests create several pools)
        return config;
    }

    public static JedisPool pool(int maxTotal, Duration maxWait) {
        return new JedisPool(poolConfig(maxTotal, maxWait), uri(System.getenv()), 5_000); // 5 s socket timeout
    }

    public static String key(Object... parts) {
        StringBuilder sb = new StringBuilder(PREFIX);
        for (int i = 0; i < parts.length; i++) {
            sb.append(i == 0 ? "" : ":").append(parts[i]);
        }
        return sb.toString();
    }

    /** Delete only this lesson's keys. SCAN walks the keyspace in steps; KEYS would block the server. */
    public static long reset(Jedis jedis) {
        ScanParams params = new ScanParams().match(PREFIX + "*").count(500);
        String cursor = ScanParams.SCAN_POINTER_START;
        long deleted = 0;
        do {
            ScanResult<String> page = jedis.scan(cursor, params);
            if (!page.getResult().isEmpty()) {
                deleted += jedis.del(page.getResult().toArray(String[]::new));
            }
            cursor = page.getCursor();
        } while (!cursor.equals(ScanParams.SCAN_POINTER_START));
        return deleted;
    }

    // ---------------------------------------------------------------------------------------------
    // 2. Arguments, not text, and 3. hashes into a record
    // ---------------------------------------------------------------------------------------------

    /** Hash plus index entry, atomically. Throws DuplicateBookException when the isbn exists. */
    public static void addBook(Jedis jedis, Book b) {
        Map<String, String> h = b.toHash();
        Object added = jedis.eval(ADD_UNIQUE, List.of(key("book", b.isbn()), key("books", "by_year")),
                List.of(h.get("isbn"), h.get("title"), h.get("author"), h.get("year"), h.get("price")));
        if (Long.valueOf(0).equals(added)) {
            throw new DuplicateBookException(b.isbn());
        }
    }

    /** DO NOT DO THIS: user text pasted into Lua becomes code (and a new cached script each time). */
    public static String unsafeScript(String title) {
        return "return redis.call('HSET', KEYS[1], 'note', '" + title + "')";
    }

    /** Any bytes survive as an argument: RESP sends each argument's length first. */
    public static boolean roundTrip(Jedis jedis, String value) {
        jedis.set(key("note"), value);
        return value.equals(jedis.get(key("note")));
    }

    public static Book getBook(Jedis jedis, String isbn) {
        Map<String, String> h = jedis.hgetAll(key("book", isbn));
        return h.isEmpty() ? null : Book.fromHash(h); // a missing key is an empty map, not an error
    }

    /** Read the index, then fetch every hash in ONE round trip with a pipeline. */
    public static List<Book> booksByYear(Jedis jedis) {
        List<String> isbns = jedis.zrange(key("books", "by_year"), 0, -1); // score order, ties by member
        List<Response<Map<String, String>>> replies = new ArrayList<>();
        try (Pipeline pipeline = jedis.pipelined()) {
            for (String isbn : isbns) {
                replies.add(pipeline.hgetAll(key("book", isbn)));
            }
            pipeline.sync();
        }
        return replies.stream().map(r -> Book.fromHash(r.get())).toList();
    }

    public static long countBooks(Jedis jedis) {
        return jedis.zcard(key("books", "by_year"));
    }

    // ---------------------------------------------------------------------------------------------
    // 4. Transactions
    // ---------------------------------------------------------------------------------------------

    /** MULTI/EXEC: queued, then run back to back; no other client's command runs in between. */
    public static List<Object> addBooksMulti(Jedis jedis, List<Book> books) {
        try (Transaction tx = jedis.multi()) {
            for (Book b : books) {
                tx.hset(key("book", b.isbn()), b.toHash());
                tx.zadd(key("books", "by_year"), b.year(), b.isbn());
            }
            return tx.exec();
        }
    }

    /**
     * One command fails at EXEC time; the one before it has already been applied. Jedis does not
     * throw: the failed command's slot in the reply list holds a JedisDataException.
     */
    public static List<String> noRollback(Jedis jedis) {
        String k = key("book", BOOKS.get(0).isbn());
        List<Object> replies;
        try (Transaction tx = jedis.multi()) {
            tx.hset(k, "price", "44.00");
            tx.hincrBy(k, "title", 1); // title is not an integer: this command fails
            replies = tx.exec();
        }
        String error = replies.get(1) instanceof JedisDataException e ? e.getMessage() : "no error";
        return List.of(error, jedis.hget(k, "price"));
    }

    /** Optimistic locking: WATCH, read, MULTI/EXEC; exec() returns null if the key changed, so retry. */
    public static BigDecimal raisePrice(Jedis jedis, String isbn, BigDecimal by) {
        String k = key("book", isbn);
        while (true) {
            jedis.watch(k);
            BigDecimal current = new BigDecimal(jedis.hget(k, "price"));
            try (Transaction tx = jedis.multi()) {
                tx.hset(k, "price", current.add(by).toPlainString());
                if (tx.exec() != null) {
                    return new BigDecimal(jedis.hget(k, "price"));
                }
            }
        }
    }

    /** A second connection changes the watched key before EXEC: the transaction is not applied. */
    public static String watchConflict(JedisPool pool, String isbn) {
        String k = key("book", isbn);
        try (Jedis mine = pool.getResource(); Jedis other = pool.getResource()) {
            mine.watch(k);
            mine.hget(k, "price");
            other.hset(k, "price", "1.00"); // someone else writes in between
            try (Transaction tx = mine.multi()) {
                tx.hset(k, "price", "99.00");
                return tx.exec() == null ? "exec() returned null, price stays " + other.hget(k, "price") : "applied";
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 6. Pool exhaustion and RedisClient
    // ---------------------------------------------------------------------------------------------

    /** Borrow every connection, then ask for one more: getResource() waits maxWait and throws. */
    public static String exhaust(JedisPool pool, int maxTotal) {
        List<Jedis> held = new ArrayList<>();
        try {
            for (int i = 0; i < maxTotal; i++) {
                held.add(pool.getResource());
            }
            try (Jedis extra = pool.getResource()) {
                return "got a connection (unexpected): " + extra.ping();
            } catch (JedisException e) {
                return e.getClass().getSimpleName() + ": " + e.getMessage() + " (cause: " + e.getCause().getClass().getSimpleName() + ")";
            }
        } finally {
            held.forEach(Jedis::close); // close() returns a pooled Jedis to its pool
        }
    }

    /** Jedis 7+: one thread-safe client with an internal pool; no borrow, no return. */
    public static RedisClient redisClient(int maxTotal) {
        ConnectionPoolConfig pool = new ConnectionPoolConfig();
        pool.setMaxTotal(maxTotal);
        pool.setJmxEnabled(false);
        return RedisClient.builder().fromURI(uri(System.getenv())).poolConfig(pool).build();
    }

    // ---------------------------------------------------------------------------------------------
    // The walkthrough
    // ---------------------------------------------------------------------------------------------

    static String describe(Book b) {
        return b.title() + " by " + b.author() + " (" + b.year() + ") " + b.price();
    }

    /** Walks through the lesson. Deterministic: only our keys are deleted first, output is sorted. */
    public static void demo(PrintStream out) {
        out.println("== 1. connect and close");
        try (JedisPool pool = pool(8, Duration.ofSeconds(2))) { // closing the pool closes its connections
            try (Jedis jedis = pool.getResource()) { // close() gives it back to the pool
                out.println("  ping: " + jedis.ping());
                String info = jedis.info("server");
                String version = info.lines().filter(l -> l.startsWith("redis_version:")).findFirst().orElseThrow();
                out.println("  server major version: " + version.substring("redis_version:".length()).split("\\.")[0]);
                out.println("  pool: active " + pool.getNumActive() + " while borrowed");
                reset(jedis);
            }
            out.println("  pool: active " + pool.getNumActive() + " after close(), idle " + pool.getNumIdle());

            try (Jedis jedis = pool.getResource()) {
                out.println("== 2. arguments, not text");
                for (Book b : BOOKS) {
                    addBook(jedis, b);
                }
                out.println("  added " + countBooks(jedis) + " books with one Lua script (KEYS and ARGV)");
                out.println("  quotes, CRLF and a fake FLUSHALL survive as a plain value: " + roundTrip(jedis, NASTY));
                out.println("  Lua built from text: " + unsafeScript(BOOKS.get(2).title()));
                try {
                    jedis.eval(unsafeScript(BOOKS.get(2).title()), List.of(key("note:lua")), List.of());
                } catch (JedisDataException e) {
                    out.println("    -> the quote in Hacker's breaks the script: " + e.getMessage().split(":")[0]);
                }

                out.println("== 3. hashes into a record");
                for (Book b : booksByYear(jedis)) {
                    out.println("  " + describe(b));
                }
                out.println("  " + getBook(jedis, BOOKS.get(1).isbn()));
                out.println("  raw hash: " + jedis.hgetAll(key("book", BOOKS.get(1).isbn())).values().stream()
                        .map(v -> v.getClass().getSimpleName()).distinct().toList());
                out.println("  missing key: " + getBook(jedis, "nope"));

                out.println("== 4. transactions");
                List<Object> replies = addBooksMulti(jedis, List.of(REFACTORING, CLEAN_CODE));
                out.println("  MULTI/EXEC replies " + replies + ": now " + countBooks(jedis) + " books");
                List<String> noRollback = noRollback(jedis);
                out.println("  EXEC with a failing command: " + noRollback.get(0) + "; the HSET before it stayed: price " + noRollback.get(1));
                out.println("  WATCH + MULTI raised a price to " + raisePrice(jedis, BOOKS.get(3).isbn(), new BigDecimal("5.00")));
                out.println("  concurrent write between WATCH and EXEC: " + watchConflict(pool, BOOKS.get(2).isbn()));

                out.println("== 5. error handling");
                try {
                    addBook(jedis, BOOKS.get(0));
                } catch (DuplicateBookException e) {
                    out.println("  duplicate isbn " + e.getMessage() + " refused by the script: DuplicateBookException");
                }
                try {
                    jedis.lpush(key("book", BOOKS.get(0).isbn()), "oops"); // a list command on a hash
                } catch (JedisDataException e) {
                    out.println("  JedisDataException: " + e.getMessage().split(" ")[0]);
                }
            }
        }

        out.println("== 6. pools");
        try (JedisPool small = pool(2, Duration.ofMillis(200))) {
            out.println("  JedisPool maxTotal=2, both borrowed: " + exhaust(small, 2));
            try (Jedis jedis = small.getResource()) {
                out.println("  after they are returned: " + jedis.ping());
            }
        }
        try (RedisClient client = redisClient(2)) {
            out.println("  RedisClient (no borrow/return): " + client.ping() + ", books " + client.zcard(key("books", "by_year")));
        }
    }

    public static void main(String[] args) {
        System.out.println("connecting to " + uri(System.getenv()).toString().replaceAll("//([^:/@]*):[^@]*@", "//$1:***@"));
        demo(System.out);
    }
}
