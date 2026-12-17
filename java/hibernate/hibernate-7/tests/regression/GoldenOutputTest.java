package regression;

import com.tutorials.hibernate7.batching.BatchingLesson;
import com.tutorials.hibernate7.bootstrapping.BootstrappingLesson;
import com.tutorials.hibernate7.caching.CachingLesson;
import com.tutorials.hibernate7.criteria.CriteriaLesson;
import com.tutorials.hibernate7.fetching.FetchingLesson;
import com.tutorials.hibernate7.hql.HqlLesson;
import com.tutorials.hibernate7.lifecycle.LifecycleLesson;
import com.tutorials.hibernate7.locking.LockingLesson;
import com.tutorials.hibernate7.mapping.MappingLesson;
import com.tutorials.hibernate7.nativequery.NativeQueryLesson;
import com.tutorials.hibernate7.relationships.RelationshipsLesson;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Databases;
import support.Golden;

/**
 * Regression suite, part 1: every lesson's printed walkthrough must match its golden file under
 * {@code tests/regression/golden}. The files are recorded on H2, so a Hibernate or H2 upgrade
 * that changes generated SQL, statement counts or column types shows up as a readable diff.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @BeforeAll
    static void onlyOnH2() {
        Databases.assumeH2();
    }

    /** Lesson 1. */
    @Test
    void bootstrapping() {
        Golden.assertMatches("01-bootstrapping", Golden.capture(BootstrappingLesson::demo));
    }

    /** Lesson 2. */
    @Test
    void mapping() {
        Golden.assertMatches("02-mapping", Golden.capture(MappingLesson::demo));
    }

    /** Lesson 3. */
    @Test
    void relationships() {
        Golden.assertMatches("03-relationships", Golden.capture(RelationshipsLesson::demo));
    }

    /** Lesson 4. */
    @Test
    void fetching() {
        Golden.assertMatches("04-fetching", Golden.capture(FetchingLesson::demo));
    }

    /** Lesson 5. */
    @Test
    void lifecycle() {
        Golden.assertMatches("05-lifecycle", Golden.capture(LifecycleLesson::demo));
    }

    /** Lesson 6. */
    @Test
    void hql() {
        Golden.assertMatches("06-hql", Golden.capture(HqlLesson::demo));
    }

    /** Lesson 7. */
    @Test
    void criteria() {
        Golden.assertMatches("07-criteria", Golden.capture(CriteriaLesson::demo));
    }

    /** Lesson 8. */
    @Test
    void nativeQueries() {
        Golden.assertMatches("08-native-queries", Golden.capture(NativeQueryLesson::demo));
    }

    /** Lesson 9. */
    @Test
    void caching() {
        Golden.assertMatches("09-caching", Golden.capture(CachingLesson::demo));
    }

    /** Lesson 10. */
    @Test
    void locking() {
        Golden.assertMatches("10-locking", Golden.capture(LockingLesson::demo));
    }

    /** Lesson 11. */
    @Test
    void batching() {
        Golden.assertMatches("11-batching", Golden.capture(BatchingLesson::demo));
    }
}
