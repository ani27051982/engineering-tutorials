package support;

import com.tutorials.springmvc5.database.Database;

/**
 * Which real database the "database" suite runs on: {@code make test-db DB=postgresql} sets the
 * environment variable {@code DB} (a {@code -Ddb=...} system property works too).
 *
 * <p>The "database" test classes are annotated {@code @EnabledIf("support.TestDatabase#isSelected")},
 * so a plain {@code mvn test} without DB skips them instead of failing for lack of a server.
 *
 * @author Animesh Kumar Dubey
 */
public final class TestDatabase {

    private TestDatabase() {
    }

    /** @return the raw DB value, or {@code null} when none was given */
    private static String raw() {
        String value = System.getProperty("db", System.getenv("DB"));
        return value == null || value.trim().isEmpty() ? null : value;
    }

    /** @return whether a database was chosen (used by {@code @EnabledIf}) */
    public static boolean isSelected() {
        return raw() != null;
    }

    /** @return the chosen database; fails when none was chosen */
    public static Database required() {
        String value = raw();
        if (value == null) {
            throw new IllegalStateException("set DB=h2|postgresql|mysql|oracle|sqlserver (make test-db DB=...)");
        }
        return Database.fromName(value);
    }
}
