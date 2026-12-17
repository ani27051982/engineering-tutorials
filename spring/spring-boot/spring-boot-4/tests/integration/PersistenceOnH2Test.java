package integration;

import com.tutorials.springboot4.SpringBoot4TutorialApplication;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import support.PersistenceContract;

/**
 * The persistence contract (Spring Data JPA, JdbcClient and JdbcTemplate on one table) on the default in-memory
 * H2 database: part of {@code make test-integration}, no server needed.
 *
 * <p>{@code webEnvironment = NONE}: persistence needs no Tomcat, and the different configuration
 * gives this class its own context and its own H2 database, so emptying the table here (the
 * CatalogSeeder's five books included) never disturbs the tests that rely on the seeded data.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot4TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PersistenceOnH2Test extends PersistenceContract {

    @Override
    protected String database() {
        return "h2";
    }
}
