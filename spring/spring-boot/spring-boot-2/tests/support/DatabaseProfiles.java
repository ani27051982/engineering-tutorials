package support;

import java.util.Arrays;
import java.util.List;
import org.springframework.test.context.ActiveProfilesResolver;

/**
 * Picks the Spring profile of the database-tagged tests from the system property {@code db}
 * ({@code make test-db DB=postgresql} passes {@code -Ddb=postgresql}).
 *
 * <p>{@code @ActiveProfiles("postgresql")} would hard-code one database; a resolver lets the
 * same test class run against whichever database the command line names. The classes that use
 * it are also annotated {@code @EnabledIfSystemProperty(named = "db", ...)}, so without the
 * property they are skipped rather than failing against a server that is not running.
 *
 * @author Animesh Kumar Dubey
 */
public final class DatabaseProfiles implements ActiveProfilesResolver {

    /** The profiles that have an application-&lt;name&gt;.yml. */
    public static final List<String> SUPPORTED = Arrays.asList("postgresql", "mysql", "oracle", "sqlserver");

    /** Regular expression for {@code @EnabledIfSystemProperty(matches = ...)}. */
    public static final String SUPPORTED_REGEX = "postgresql|mysql|oracle|sqlserver";

    /** @return the database named by {@code -Ddb=...} */
    public static String current() {
        String db = System.getProperty("db", "").trim();
        if (!SUPPORTED.contains(db)) {
            throw new IllegalStateException("-Ddb must be one of " + SUPPORTED + ", got '" + db + "'");
        }
        return db;
    }

    @Override
    public String[] resolve(Class<?> testClass) {
        return new String[] {current()};
    }
}
