package integration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate5.batching.BatchingLesson;
import com.tutorials.hibernate5.bootstrapping.BootstrappingLesson;
import com.tutorials.hibernate5.caching.CachingLesson;
import com.tutorials.hibernate5.criteria.CriteriaLesson;
import com.tutorials.hibernate5.fetching.FetchingLesson;
import com.tutorials.hibernate5.hql.HqlLesson;
import com.tutorials.hibernate5.lifecycle.LifecycleLesson;
import com.tutorials.hibernate5.locking.LockingLesson;
import com.tutorials.hibernate5.mapping.MappingLesson;
import com.tutorials.hibernate5.model.Genre;
import com.tutorials.hibernate5.nativequery.NativeQueryLesson;
import com.tutorials.hibernate5.relationships.RelationshipsLesson;
import com.tutorials.hibernate5.support.Db;
import com.tutorials.hibernate5.support.JdbcCounts;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import java.io.PrintStream;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Databases;
import support.Golden;

/**
 * Every lesson against a real database (PostgreSQL, MySQL, Oracle or SQL Server), chosen with
 * {@code DB=...} or {@code -Ddb=...}: {@code make test-db DB=postgresql}. Skipped on H2.
 *
 * <p>The database is reached through this module's own namespace ({@link Db#NAMESPACE}) and every
 * lesson creates and drops its tables, so the tests can run again and again.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@Tag("database")
class DatabaseIntegrationTest {

    @BeforeAll
    static void requireRealDatabase() {
        Databases.assumeRealDatabase();
    }

    private static void runs(String header, Consumer<PrintStream> demo) {
        String output = Golden.capture(demo);
        assertTrue(output.startsWith(header), output);
    }

    /**
     * Hibernate 5 uses the versioned dialect class the Library sets, and 5.6's own resolver picks
     * the same class for this database version.
     */
    @Test
    void dialectIsTheVersionedClass() {
        String expected = Map.of(Db.POSTGRESQL, "PostgreSQL10Dialect", Db.MYSQL, "MySQL8Dialect",
                Db.ORACLE, "Oracle12cDialect", Db.SQLSERVER, "SQLServer2016Dialect").get(Db.current());
        try (Library library = Library.open("db_dialect")) {
            assertEquals(expected, library.dialectName());
        }
        assertEquals(expected, BootstrappingLesson.resolvedDialect(Db.current()));
        runs("== Lesson 1", BootstrappingLesson::demo);
    }

    /** Ids, enum and converter on the real column types. */
    @Test
    void mapping() {
        try (Library library = Library.open("db_mapping")) {
            long[] counts = MappingLesson.identityVersusSequence(library);
            assertEquals(3, counts[0]);
            assertEquals(4, counts[2]);
        }
        // Hibernate 5 has no SchemaManager to truncate with; a fresh library starts empty.
        try (Library library = Library.open("db_mapping_seeded")) {
            SampleData.seed(library);
            List<String> raw = MappingLesson.rawColumns(library);
            assertEquals("genre='PROGRAMMING'", raw.get(0));
            assertEquals("keywords='api,java'", raw.get(1));
        }
        runs("== Lesson 2", MappingLesson::demo);
    }

    /** Owning sides, cascades and orphan removal. */
    @Test
    void relationships() {
        try (Library library = Library.open("db_relationships")) {
            SampleData.seed(library);
            assertEquals(2, RelationshipsLesson.cascadePersist(library));
            assertArrayEquals(new long[] {1, 2, 2}, RelationshipsLesson.manyToMany(library));
        }
        runs("== Lesson 3", RelationshipsLesson::demo);
    }

    /** The statement counts do not depend on the database. */
    @Test
    void fetching() {
        try (Library library = Library.open("db_fetching")) {
            SampleData.seed(library);
            assertEquals(1 + SampleData.AUTHORS, FetchingLesson.nPlusOne(library));
            assertArrayEquals(new long[] {1, SampleData.BOOKS}, FetchingLesson.joinFetch(library));
            assertArrayEquals(new long[] {1, SampleData.AUTHORS}, FetchingLesson.joinFetchDistinct(library));
            assertArrayEquals(new long[] {1, SampleData.AUTHORS}, FetchingLesson.entityGraph(library));
        }
        assertEquals(4, FetchingLesson.batchFetching());
        runs("== Lesson 4", FetchingLesson::demo);
    }

    /** States and flush modes behave the same everywhere. */
    @Test
    void lifecycle() {
        runs("== Lesson 5", LifecycleLesson::demo);
    }

    /** HQL (including portable listagg), Criteria and native SQL agree on this database. */
    @Test
    void queries() {
        try (Library library = Library.open("db_queries")) {
            SampleData.seed(library);
            assertEquals(List.of("Homo Deus", "Sapiens"), HqlLesson.titlesByGenre(library, Genre.HISTORY));
            assertEquals(HqlLesson.programmingSummaries(library), CriteriaLesson.programmingSummaries(library));
            assertEquals(HqlLesson.page(library, 1, 4), CriteriaLesson.page(library, 1, 4));
            assertEquals(HqlLesson.tagsPerBook(library), NativeQueryLesson.tagsPerBook(library));
        }
        runs("== Lesson 6", HqlLesson::demo);
        runs("== Lesson 7", CriteriaLesson::demo);
        runs("== Lesson 8", NativeQueryLesson::demo);
    }

    /** The caches work the same on top of any database. */
    @Test
    void caching() {
        try (Library library = CachingLesson.open("db_caching")) {
            SampleData.seed(library);
            assertTrue(CachingLesson.cachedQuery(library).contains("misses 1"));
            assertTrue(CachingLesson.cachedQuery(library).contains("0 SELECT, query cache hits 1"));
        }
        runs("== Lesson 9", CachingLesson::demo);
    }

    /** Version checks need no database support; pessimistic locks use the dialect's syntax. */
    @Test
    void locking() {
        runs("== Lesson 10", LockingLesson::demo);
        try (Library library = LockingLesson.open("db_locking", new com.tutorials.hibernate5.support.SqlLog())) {
            SampleData.seed(library);
            // StaleStateException, or its subclass StaleObjectStateException (seen on SQL Server).
            String result = LockingLesson.concurrentUpdate(library);
            assertTrue(result.matches(".*OptimisticLockException <- Stale(Object)?StateException.*"), result);
        }
    }

    /** Sequence ids batch on every database; IDENTITY never does. */
    @Test
    void batching() {
        try (Library library = BatchingLesson.open("db_batching", true)) {
            JdbcCounts books = (JdbcCounts) BatchingLesson.insertBooks(library, 50, 20)[0];
            assertEquals(4, books.batches());
            assertEquals(0, BatchingLesson.insertTags(library, 10).batches());
        }
        runs("== Lesson 11", BatchingLesson::demo);
    }
}
