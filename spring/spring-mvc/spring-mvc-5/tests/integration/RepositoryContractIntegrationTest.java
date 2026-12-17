package integration;

import com.tutorials.springmvc5.database.StorageProfiles;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import support.BookRepositoryContract;
import support.DatabaseRepositoryContract;

/**
 * The repository contract against all three implementations, the database ones on H2 in memory
 * (no server needed). The same tests run on PostgreSQL, MySQL, Oracle and SQL Server in
 * {@code database.RealDatabaseTest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class RepositoryContractIntegrationTest {

    /** The default store: a map in the heap. */
    @Nested
    class InMemory extends BookRepositoryContract {
        @Override
        protected String profile() {
            return StorageProfiles.MEMORY;
        }
    }

    /** NamedParameterJdbcTemplate + hand-written SQL, on H2. */
    @Nested
    class JdbcOnH2 extends DatabaseRepositoryContract {
        @Override
        protected String profile() {
            return StorageProfiles.JDBC;
        }
    }

    /** Hibernate + JPQL, on H2. */
    @Nested
    class JpaOnH2 extends DatabaseRepositoryContract {
        @Override
        protected String profile() {
            return StorageProfiles.JPA;
        }
    }
}
