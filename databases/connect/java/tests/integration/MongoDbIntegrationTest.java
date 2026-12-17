package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mongodb.MongoBulkWriteException;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.InsertManyOptions;
import com.tutorials.connect.mongodb.Book;
import com.tutorials.connect.mongodb.MongoDbExample;
import java.math.BigDecimal;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Dbs;

/**
 * Integration tests for {@link MongoDbExample} against the MongoDB replica set from
 * docker-compose.yml (skipped unless DBS contains mongodb). Each test starts from an empty
 * {@code t_connect_java.books} collection.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class MongoDbIntegrationTest {

    private MongoClient client;
    private MongoCollection<Book> books;

    @BeforeEach
    void open() {
        Dbs.require("mongodb");
        client = MongoDbExample.connect();
        books = MongoDbExample.reset(client);
        MongoDbExample.addBooks(books, MongoDbExample.BOOKS);
    }

    @AfterEach
    void close() {
        if (client != null) {
            client.getDatabase(MongoDbExample.DB_NAME).drop();
            client.close();
        }
    }

    @Test
    void crudRoundTripsThroughThePojoCodec() {
        assertEquals(MongoDbExample.BOOKS.get(2), books.find(MongoDbExample.byTitle("Hacker's Delight")).first());
        assertEquals(1, MongoDbExample.raisePrice(books, MongoDbExample.BOOKS.get(1).getIsbn(), new BigDecimal("0.01")));
        assertEquals(new BigDecimal("40.00"), books.find(com.mongodb.client.model.Filters.eq("isbn", MongoDbExample.BOOKS.get(1).getIsbn())).first().getPrice());
        assertEquals(1, MongoDbExample.deleteBook(books, MongoDbExample.BOOKS.get(3).getIsbn()));
        assertEquals(3, books.countDocuments());
    }

    @Test
    void concatenatedJsonLeaksAndTypedFiltersDoNot() {
        assertEquals(4, books.countDocuments(MongoDbExample.unsafeFilter(MongoDbExample.INJECTION)));
        assertEquals(0, books.countDocuments(MongoDbExample.byTitle(MongoDbExample.INJECTION)));
        assertEquals(0, MongoDbExample.find(books, MongoDbExample.authorStartsWith(".*")).size());
        assertEquals(1, MongoDbExample.find(books, MongoDbExample.authorStartsWith("Martin")).size());
    }

    @Test
    void aggregationGroupsByDecade() {
        List<Document> rows = MongoDbExample.decadeReport(books);
        assertEquals(2, rows.size()); // 2010s (2012, 2017, 2018) and 2020s (2022)
        assertEquals(2010, rows.get(0).getInteger("decade"));
        assertEquals(3, rows.get(0).getInteger("books"));
        assertEquals(new BigDecimal("44.99"), rows.get(0).get("avgPrice", org.bson.types.Decimal128.class).bigDecimalValue());
    }

    @Test
    void aTransactionAbortsTheWholeBatchOnADuplicate() {
        MongoWriteException e = assertThrows(MongoWriteException.class,
                () -> MongoDbExample.addBooksAtomically(client, books, List.of(MongoDbExample.REFACTORING, MongoDbExample.BOOKS.get(0))));
        assertTrue(MongoDbExample.isUniqueViolation(e));
        assertEquals(4, books.countDocuments());
        MongoDbExample.addBooksAtomically(client, books, List.of(MongoDbExample.REFACTORING));
        assertEquals(5, books.countDocuments());
    }

    @Test
    void unorderedInsertManyReportsEveryDuplicate() {
        MongoBulkWriteException e = assertThrows(MongoBulkWriteException.class,
                () -> books.insertMany(MongoDbExample.BOOKS.subList(0, 2), new InsertManyOptions().ordered(false)));
        assertEquals(2, e.getWriteErrors().size());
        assertTrue(MongoDbExample.isUniqueViolation(e));
    }

    @Test
    void aPoolOfTwoServesManyThreads() throws Exception {
        MongoDbExample.OpenedConnections opened = new MongoDbExample.OpenedConnections();
        try (MongoClient small = MongoClients.create(MongoDbExample.settings(MongoDbExample.url(System.getenv()), 2, opened))) {
            assertEquals(50, MongoDbExample.concurrentReads(small, 50));
            assertTrue(opened.count() <= 2, "opened " + opened.count());
        }
    }
}
