package integration;

import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import support.DatabaseProfiles;
import support.PersistenceContract;

/**
 * The same persistence contract on a real database: {@code make test-db DB=postgresql} (or mysql,
 * oracle, sqlserver) runs this class with that Spring profile, so Boot connects to the server
 * described in {@code application-<db>.yml} and runs {@code db/<db>/schema.sql} first.
 *
 * <ul>
 *   <li>{@code @Tag("database")}: not part of {@code make test}; only {@code -Dgroups=database} selects it.</li>
 *   <li>{@code @EnabledIfSystemProperty}: without {@code -Ddb=...} the class is skipped, not failed.</li>
 *   <li>{@code @ActiveProfiles(resolver = ...)}: the profile comes from {@code -Ddb}, see {@link DatabaseProfiles}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Tag("database")
@EnabledIfSystemProperty(named = "db", matches = DatabaseProfiles.SUPPORTED_REGEX)
@SpringBootTest(classes = SpringBoot3TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles(resolver = DatabaseProfiles.class)
class PersistenceOnDatabaseTest extends PersistenceContract {

    @Override
    protected String database() {
        return DatabaseProfiles.current();
    }
}
