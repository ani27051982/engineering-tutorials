package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate5.batching.BatchingLesson;
import com.tutorials.hibernate5.fetching.FetchingLesson;
import com.tutorials.hibernate5.hql.HqlLesson;
import com.tutorials.hibernate5.model.Book;
import com.tutorials.hibernate5.model.Genre;
import com.tutorials.hibernate5.model.Tag;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.Test;

/**
 * Regression suite, part 2: named tests for mistakes that are easy to reintroduce. Each name says
 * what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@org.junit.jupiter.api.Tag("regression")
class BehaviourRegressionTest {

    /** hibernate-jcache on the class path would switch the L2 cache on; Library keeps it off. */
    @Test
    void secondLevelCacheIsOffOutsideTheCachingLesson() {
        try (Library library = Library.open("reg_no_l2")) {
            SampleData.seed(library);
            Long id = library.fromTransaction(s -> s.createQuery(
                    "select b.id from Book b where b.isbn = 'B01'", Long.class).getSingleResult());
            library.fromTransaction(s -> s.find(Book.class, id));
            library.resetCounters();
            library.fromTransaction(s -> s.find(Book.class, id));
            assertEquals(1, library.statements(), "a second session must hit the database");
            assertEquals(0, library.statistics().getSecondLevelCacheHitCount());
        }
    }

    /** An id-based hashCode would lose the entity from a HashSet once persist sets the id. */
    @Test
    void entityStaysFindableInHashSetAcrossPersist() {
        try (Library library = Library.open("reg_hashset")) {
            library.inTransaction(session -> {
                Tag tag = new Tag("stable");
                Set<Tag> set = new HashSet<>(Set.of(tag));
                session.persist(tag); // IDENTITY: the id is set right here
                assertTrue(set.contains(tag));
            });
        }
    }

    /** Somebody "simplifying" Tag to SEQUENCE or Book to IDENTITY changes lesson 11's point. */
    @Test
    void identityIdsAreNeverBatched() {
        try (Library library = BatchingLesson.open("reg_identity", true)) {
            assertEquals(0, BatchingLesson.insertTags(library, 25).batches());
        }
    }

    /**
     * Hibernate 5 returns one parent per joined child row from a collection join fetch, and
     * {@code distinct} removes them. If an upgrade changes either, the lesson text is wrong.
     */
    @Test
    void joinFetchDuplicatesParentsUnlessDistinct() {
        try (Library library = Library.open("reg_join_fetch")) {
            SampleData.seed(library);
            assertEquals(SampleData.BOOKS, FetchingLesson.joinFetch(library)[1]);
            assertEquals(SampleData.AUTHORS, FetchingLesson.joinFetchDistinct(library)[1]);
        }
    }

    /** A bulk update leaves loaded entities stale until refresh. */
    @Test
    void bulkUpdateBypassesThePersistenceContext() {
        try (Library library = Library.open("reg_bulk")) {
            SampleData.seed(library);
            String[] result = HqlLesson.bulkUpdate(library);
            assertEquals("14.99", result[1]);
            assertFalse(result[1].equals(result[2]));
        }
    }

    /** Book.author must stay LAZY: an EAGER to-one would load every author with every book. */
    @Test
    void manyToOneStaysLazy() {
        try (Library library = Library.open("reg_lazy")) {
            SampleData.seed(library);
            library.resetCounters();
            library.inTransaction(s -> s.createQuery("from Book", Book.class).getResultList());
            assertEquals(1, library.statements());
        }
    }

    /** Ids come from a sequence with allocationSize 50: 60 books need only a couple of calls. */
    @Test
    void sequencePoolsFiftyIdsPerCall() {
        try (Library library = Library.open("reg_pooled")) {
            library.resetCounters();
            library.inTransaction(session -> {
                com.tutorials.hibernate5.model.Author author = new com.tutorials.hibernate5.model.Author("Pool", null);
                for (int i = 0; i < 60; i++) {
                    author.addBook(new Book("P" + i, "Pooled " + i, Genre.SCIENCE, BigDecimal.ONE, LocalDate.of(2000, 1, 1)));
                }
                session.persist(author);
            });
            // author_seq: 2 calls; book_seq: 3 calls for 60 ids (pooled optimizer), 61 inserts
            assertTrue(library.statements() < 61 + 10, "statements: " + library.statements());
        }
    }

    /** A lazy proxy keeps its fields null: equals must call the getter, or a real book never equals its own proxy. */
    @Test
    void entityEqualsItsLazyProxy() {
        try (Library library = Library.open("reg_proxy_equals")) {
            SampleData.seed(library);
            library.inTransaction(session -> {
                Long bookId = session.createQuery("select b.id from Book b where b.isbn = 'B04'", Long.class)
                        .getSingleResult();
                Long tagId = session.createQuery("select t.id from Tag t where t.name = 'java'", Long.class)
                        .getSingleResult();
                Book bookProxy = session.getReference(Book.class, bookId);
                Tag tagProxy = session.getReference(Tag.class, tagId);
                assertFalse(Hibernate.isInitialized(bookProxy));
                assertEquals(new Book("B04", "Same ISBN", Genre.PROGRAMMING, BigDecimal.ONE, null), bookProxy);
                assertEquals(new Tag("java"), tagProxy);
            });
        }
    }
}
