package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate5.model.Author;
import com.tutorials.hibernate5.nativequery.NativeQueryLesson;
import com.tutorials.hibernate5.support.Db;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for lesson 8: the three result styles and database-specific SQL.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class NativeQueryLessonTest {

    /** Scalars, managed entities and constructor results. */
    @Test
    void readsScalarsEntitiesAndRecords() {
        try (Library library = Library.open("unit_native")) {
            SampleData.seed(library);
            assertEquals(List.of("Homo Deus=16.99", "Sapiens=14.99"), NativeQueryLesson.scalars(library));
            assertEquals(List.of("Java Concurrency in Practice (managed=true)", "Spring in Action (managed=true)"),
                    NativeQueryLesson.entities(library));
            assertEquals("Emma", NativeQueryLesson.summaries(library).get(0).title());
            assertEquals(5, NativeQueryLesson.tagsPerBook(library).size());
            assertTrue(NativeQueryLesson.jdbcProduct(library).length() > 0);
        }
    }

    /** Each database gets its own string-aggregation function. */
    @Test
    void sqlDiffersPerDatabase() {
        assertTrue(NativeQueryLesson.tagListSql(Db.POSTGRESQL).contains("string_agg(t.name, ',' order by"));
        assertTrue(NativeQueryLesson.tagListSql(Db.MYSQL).contains("group_concat"));
        assertTrue(NativeQueryLesson.tagListSql(Db.SQLSERVER).contains("string_agg(t.name, ',') within group"));
        assertTrue(NativeQueryLesson.tagListSql(Db.ORACLE).contains("listagg"));
        assertTrue(NativeQueryLesson.tagListSql(Db.H2).contains("listagg"));
    }

    /** A native query misses changes still waiting for a flush, unless it says which tables it reads. */
    @Test
    void nativeQueryNeedsItsTablesToSeePendingChanges() {
        try (Library library = Library.open("unit_native_flush")) {
            library.inTransaction(session -> {
                session.persist(new Author("Unflushed", null));
                String sql = "select count(*) from author where name = 'Unflushed'";
                assertEquals(0, ((Number) session.createNativeQuery(sql).getSingleResult()).intValue());
                assertEquals(1, ((Number) session.createNativeQuery(sql)
                        .addSynchronizedEntityClass(Author.class).getSingleResult()).intValue());
            });
        }
    }
}
