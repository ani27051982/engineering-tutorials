package com.tutorials.connect.mongodb;

import static com.mongodb.client.model.Accumulators.avg;
import static com.mongodb.client.model.Accumulators.sum;
import static com.mongodb.client.model.Aggregates.group;
import static com.mongodb.client.model.Aggregates.match;
import static com.mongodb.client.model.Aggregates.project;
import static com.mongodb.client.model.Aggregates.sort;
import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.gte;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Filters.lt;
import static com.mongodb.client.model.Filters.regex;
import static com.mongodb.client.model.Projections.computed;
import static com.mongodb.client.model.Projections.excludeId;
import static com.mongodb.client.model.Projections.fields;
import static com.mongodb.client.model.Projections.include;
import static com.mongodb.client.model.Sorts.ascending;
import static org.bson.codecs.configuration.CodecRegistries.fromProviders;
import static org.bson.codecs.configuration.CodecRegistries.fromRegistries;

import com.mongodb.ConnectionString;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoWriteException;
import com.mongodb.bulk.BulkWriteError;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.InsertManyOptions;
import com.mongodb.client.model.Updates;
import com.mongodb.event.ConnectionCreatedEvent;
import com.mongodb.event.ConnectionPoolListener;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.bson.BsonDocument;
import org.bson.Document;
import org.bson.codecs.configuration.CodecRegistry;
import org.bson.codecs.pojo.PojoCodecProvider;
import org.bson.conversions.Bson;
import org.bson.types.Decimal128;

/**
 * Connecting a Java application to MongoDB with the official synchronous driver.
 *
 * <p>What this lesson teaches, in the order an application needs it:
 * <ol>
 *   <li>the connection string from an environment variable, {@link MongoClientSettings} for the
 *       pool and timeouts, and ONE {@link MongoClient} closed by try-with-resources;</li>
 *   <li>CRUD through the POJO codec: {@code MongoCollection<Book>} reads and writes {@link Book}
 *       objects directly (insertOne, insertMany, find, updateOne, deleteOne);</li>
 *   <li>filters built with the {@code Filters} helpers, and the MongoDB version of SQL injection:
 *       building a filter by concatenating JSON text;</li>
 *   <li>an aggregation pipeline built with {@code Aggregates} (books and average price per decade);</li>
 *   <li>a multi-document transaction with {@code ClientSession.withTransaction};</li>
 *   <li>error handling: a duplicate key is a {@link MongoWriteException} with code 11000 and
 *       {@link ErrorCategory#DUPLICATE_KEY};</li>
 *   <li>the connection pool every MongoClient owns, observed with a {@link ConnectionPoolListener}.</li>
 * </ol>
 *
 * <p>Gotchas worth remembering:
 * <ul>
 *   <li>{@code MongoClients.create} does not connect: monitoring starts in the background and a
 *       wrong host shows up at the first operation, after serverSelectionTimeout. Ping at startup.</li>
 *   <li>One MongoClient per application (it is thread-safe and owns the pool). Creating one per
 *       request opens and tears down connections every time.</li>
 *   <li>{@code Filters.eq("title", input)} always compares a value. {@code Document.parse} of a
 *       string with the input pasted in lets the input add operators.</li>
 *   <li>Inside {@code withTransaction} every operation must take the session; an operation without
 *       it runs outside the transaction and is not rolled back.</li>
 *   <li>Transactions need a replica set (docker-compose runs a one-node one).</li>
 * </ul>
 *
 * <p>Run it (from databases/connect/java, MongoDB running): {@code make run DEMO=com.tutorials.connect.mongodb.MongoDbExample},
 * or {@code MONGODB_URL=mongodb://host:27017/?replicaSet=rs0 make run DEMO=...}.
 *
 * @author Animesh Kumar Dubey
 */
public final class MongoDbExample {

    public static final String DB_NAME = "t_connect_java";
    public static final String DEFAULT_URL = "mongodb://localhost:27017/?replicaSet=rs0&directConnection=true";
    public static final int DUPLICATE_KEY = 11000;

    public static final List<Book> BOOKS = List.of(
            new Book("9780134685991", "Effective Java", "Joshua Bloch", 2018, new BigDecimal("45.00")),
            new Book("9781449373320", "Designing Data-Intensive Applications", "Martin Kleppmann", 2017, new BigDecimal("39.99")),
            new Book("9780321842688", "Hacker's Delight", "Henry S. Warren", 2012, new BigDecimal("49.99")),
            new Book("9781492056355", "Fluent Python", "Luciano Ramalho", 2022, new BigDecimal("59.99")));
    public static final Book REFACTORING = new Book("9780134757599", "Refactoring", "Martin Fowler", 2018, new BigDecimal("47.99"));
    public static final Book CLEAN_CODE = new Book("9780132350884", "Clean Code", "Robert C. Martin", 2008, new BigDecimal("37.49"));

    /**
     * What an attacker types into a "title" search box when the filter is built as JSON text: the
     * second {@code title} key replaces the first, and {@code $comment} (a harmless query option)
     * swallows the closing quote.
     */
    public static final String INJECTION = "', title: {$ne: null}, $comment: '";

    private MongoDbExample() {
    }

    // ---------------------------------------------------------------------------------------------
    // 1. Settings and the client
    // ---------------------------------------------------------------------------------------------

    /** The connection string from MONGODB_URL, with the docker-compose value as the default. */
    public static String url(Map<String, String> env) {
        return env.getOrDefault("MONGODB_URL", DEFAULT_URL);
    }

    /** The default codecs (String, Decimal128, ...) plus the POJO codec for classes like {@link Book}. */
    public static CodecRegistry codecs() {
        return fromRegistries(MongoClientSettings.getDefaultCodecRegistry(),
                fromProviders(PojoCodecProvider.builder().automatic(true).build()));
    }

    /**
     * Client settings: the URL, the codecs, and the pool. {@code listener} may be null.
     * maxSize is per server (default 100); maxWaitTime is how long an operation waits for a free
     * connection before MongoTimeoutException.
     */
    public static MongoClientSettings settings(String url, int maxPoolSize, ConnectionPoolListener listener) {
        return MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString(url))
                .applicationName("t_connect_java")
                .codecRegistry(codecs())
                .applyToClusterSettings(b -> b.serverSelectionTimeout(5, TimeUnit.SECONDS))
                .applyToConnectionPoolSettings(b -> {
                    b.maxSize(maxPoolSize).minSize(0)
                            .maxWaitTime(2, TimeUnit.SECONDS)
                            .maxConnectionIdleTime(60, TimeUnit.SECONDS);
                    if (listener != null) {
                        b.addConnectionPoolListener(listener);
                    }
                })
                .build();
    }

    public static MongoClient connect() {
        return MongoClients.create(settings(url(System.getenv()), 10, null));
    }

    /** Drop the lesson's database and create {@code books} with a unique index on isbn. */
    public static MongoCollection<Book> reset(MongoClient client) {
        client.getDatabase(DB_NAME).drop();
        MongoCollection<Book> books = client.getDatabase(DB_NAME).getCollection("books", Book.class);
        books.createIndex(Indexes.ascending("isbn"), new IndexOptions().unique(true).name("books_isbn_key"));
        return books;
    }

    // ---------------------------------------------------------------------------------------------
    // 2. CRUD with the POJO codec and 3. filters
    // ---------------------------------------------------------------------------------------------

    public static void addBook(MongoCollection<Book> books, Book book) {
        books.insertOne(book);
    }

    public static int addBooks(MongoCollection<Book> books, List<Book> items) {
        return books.insertMany(items).getInsertedIds().size();
    }

    /** The right way: the title is a value inside a typed filter, whatever characters it holds. */
    public static Bson byTitle(String title) {
        return eq("title", title);
    }

    /** DO NOT DO THIS: JSON text with the input pasted in lets the input add its own operators. */
    public static Document unsafeFilter(String title) {
        return Document.parse("{ title: '" + title + "' }");
    }

    /** User text inside a regex is a pattern too: Pattern.quote makes it literal. */
    public static Bson authorStartsWith(String prefix) {
        return regex("author", "^" + Pattern.quote(prefix));
    }

    public static List<Book> find(MongoCollection<Book> books, Bson filter) {
        return books.find(filter).sort(ascending("year", "isbn")).into(new ArrayList<>());
    }

    /** $inc on a Decimal128 field: exact decimal arithmetic on the server. Returns modified count. */
    public static long raisePrice(MongoCollection<Book> books, String isbn, BigDecimal by) {
        return books.updateOne(eq("isbn", isbn), Updates.inc("price", new Decimal128(by))).getModifiedCount();
    }

    public static long deleteBook(MongoCollection<Book> books, String isbn) {
        return books.deleteOne(eq("isbn", isbn)).getDeletedCount();
    }

    // ---------------------------------------------------------------------------------------------
    // 4. Aggregation
    // ---------------------------------------------------------------------------------------------

    /** Books and average price per decade, for books from 2000 on. */
    public static List<Bson> decadePipeline() {
        Document decade = new Document("$subtract", List.of("$year", new Document("$mod", List.of("$year", 10))));
        return List.of(
                match(gte("year", 2000)),
                group(decade, sum("books", 1), avg("avgPrice", "$price")),
                project(fields(excludeId(), computed("decade", "$_id"), include("books"),
                        computed("avgPrice", new Document("$round", List.of("$avgPrice", 2))))),
                sort(ascending("decade")));
    }

    public static List<Document> decadeReport(MongoCollection<Book> books) {
        return books.aggregate(decadePipeline(), Document.class).into(new ArrayList<>());
    }

    /** A pipeline stage as JSON, the way the driver sends it (for tests and for reading). */
    public static String toJson(Bson stage) {
        return stage.toBsonDocument(BsonDocument.class, codecs()).toJson();
    }

    // ---------------------------------------------------------------------------------------------
    // 5. Transactions and 6. error handling
    // ---------------------------------------------------------------------------------------------

    /** All or nothing: withTransaction commits, or aborts and rethrows (it retries transient errors). */
    public static void addBooksAtomically(MongoClient client, MongoCollection<Book> books, List<Book> items) {
        try (ClientSession session = client.startSession()) {
            session.withTransaction(() -> {
                for (Book book : items) {
                    books.insertOne(session, book); // the session argument is what makes it part of the transaction
                }
                return null;
            });
        }
    }

    /** Code 11000 for one write, or for any write of a bulk operation. */
    public static boolean isUniqueViolation(Throwable e) {
        if (e instanceof MongoWriteException w) {
            return w.getError().getCategory() == ErrorCategory.DUPLICATE_KEY;
        }
        if (e instanceof MongoBulkWriteException b) {
            return b.getWriteErrors().stream().anyMatch(err -> err.getCode() == DUPLICATE_KEY);
        }
        return false;
    }

    // ---------------------------------------------------------------------------------------------
    // 7. The connection pool
    // ---------------------------------------------------------------------------------------------

    /** Counts the connections a pool opens (monitoring connections are separate and not counted). */
    public static final class OpenedConnections implements ConnectionPoolListener {
        private final AtomicInteger opened = new AtomicInteger();

        @Override
        public void connectionCreated(ConnectionCreatedEvent event) {
            opened.incrementAndGet();
        }

        public int count() {
            return opened.get();
        }
    }

    /** {@code tasks} virtual threads share one client: they queue for the pooled connections. */
    public static int concurrentReads(MongoClient client, int tasks) throws Exception {
        MongoCollection<Book> books = client.getDatabase(DB_NAME).getCollection("books", Book.class);
        List<Future<Long>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < tasks; i++) {
                results.add(executor.submit(() -> books.countDocuments()));
            }
        }
        int answered = 0;
        for (Future<Long> f : results) {
            answered += f.get() >= 0 ? 1 : 0;
        }
        return answered;
    }

    // ---------------------------------------------------------------------------------------------
    // The walkthrough
    // ---------------------------------------------------------------------------------------------

    static String describe(Book b) {
        return b.getTitle() + " by " + b.getAuthor() + " (" + b.getYear() + ") " + b.getPrice();
    }

    /** Walks through the lesson. Deterministic: the database is dropped first, no ObjectIds printed. */
    public static void demo(PrintStream out) {
        out.println("== 1. connect and close");
        try (MongoClient client = connect()) { // close() shuts the pool and the monitor threads
            Document admin = client.getDatabase("admin").runCommand(new Document("ping", 1));
            out.println("  ping: " + admin.get("ok"));
            String version = client.getDatabase("admin").runCommand(new Document("buildInfo", 1)).getString("version");
            out.println("  server major version: " + version.split("\\.")[0]);
            String setName = client.getDatabase("admin").runCommand(new Document("hello", 1)).getString("setName");
            out.println("  replica set: " + setName + " (transactions need one)");
            MongoCollection<Book> books = reset(client);

            out.println("== 2. CRUD with the POJO codec");
            addBook(books, BOOKS.get(0));
            out.println("  insertMany inserted " + addBooks(books, BOOKS.subList(1, BOOKS.size())) + " more");
            out.println("  find(byTitle) -> " + books.find(byTitle("Hacker's Delight")).first());
            out.println("  updateOne $inc price by 1.01: modified " + raisePrice(books, BOOKS.get(1).getIsbn(), new BigDecimal("1.01"))
                    + ", now " + books.find(eq("isbn", BOOKS.get(1).getIsbn())).first().getPrice());
            Document raw = client.getDatabase(DB_NAME).getCollection("books")
                    .find(eq("isbn", BOOKS.get(1).getIsbn())).projection(fields(excludeId(), include("price"))).first();
            out.println("  price is stored as " + raw.get("price").getClass().getSimpleName());
            out.println("  deleteOne: deleted " + deleteBook(books, BOOKS.get(3).getIsbn()) + ", then re-inserted");
            addBook(books, BOOKS.get(3));

            out.println("== 3. filters");
            out.println("  and(gte year 2015, lt price 50):");
            for (Book b : find(books, and(gte("year", 2015), lt("price", new Decimal128(new BigDecimal("50")))))) {
                out.println("    " + describe(b));
            }
            out.println("  in author [Joshua Bloch, Luciano Ramalho]: "
                    + find(books, in("author", "Joshua Bloch", "Luciano Ramalho")).size() + " books");
            out.println("  regex from user text, quoted: " + find(books, authorStartsWith(".*")).size() + " matches for '.*'");
            out.println("  JSON built from text: " + unsafeFilter(INJECTION).toJson());
            out.println("    -> " + books.countDocuments(unsafeFilter(INJECTION)) + " books: every book leaked (operator injection)");
            out.println("  Filters.eq with the same input: " + toJson(byTitle(INJECTION)) + " -> "
                    + books.countDocuments(byTitle(INJECTION)) + " books");

            out.println("== 4. aggregation");
            for (Bson stage : decadePipeline()) {
                out.println("  stage " + toJson(stage));
            }
            for (Document row : decadeReport(books)) {
                out.println("  " + row.get("decade") + "s: books " + row.get("books") + ", average price " + row.get("avgPrice"));
            }

            out.println("== 5. transactions");
            try {
                addBooksAtomically(client, books, List.of(REFACTORING, BOOKS.get(1))); // duplicate: all must go
            } catch (MongoWriteException e) {
                out.println("  batch with a duplicate aborted: still " + books.countDocuments() + " books");
            }
            addBooksAtomically(client, books, List.of(REFACTORING, CLEAN_CODE));
            out.println("  clean batch committed: now " + books.countDocuments() + " books");

            out.println("== 6. error handling");
            try {
                addBook(books, BOOKS.get(0));
            } catch (MongoWriteException e) {
                out.println("  MongoWriteException: code " + e.getError().getCode() + ", category " + e.getError().getCategory());
                out.println("  isUniqueViolation: " + isUniqueViolation(e));
            }
            try {
                books.insertMany(List.of(BOOKS.get(2), BOOKS.get(3)), new InsertManyOptions().ordered(false));
            } catch (MongoBulkWriteException e) {
                out.println("  insertMany(ordered=false): MongoBulkWriteException, codes "
                        + e.getWriteErrors().stream().map(BulkWriteError::getCode).sorted().toList()
                        + ", isUniqueViolation: " + isUniqueViolation(e));
            }
        }

        out.println("== 7. connection pool");
        OpenedConnections opened = new OpenedConnections();
        try (MongoClient client = MongoClients.create(settings(url(System.getenv()), 2, opened))) {
            out.println("  maxSize: " + 2);
            out.println("  20 virtual threads, one client: " + concurrentReads(client, 20) + " reads answered");
            out.println("  connections the pool opened: at most 2: " + (opened.count() <= 2));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static void main(String[] args) {
        System.out.println("connecting to " + url(System.getenv()).replaceAll("//([^:/@]+):[^@]*@", "//$1:***@"));
        demo(System.out);
    }
}
