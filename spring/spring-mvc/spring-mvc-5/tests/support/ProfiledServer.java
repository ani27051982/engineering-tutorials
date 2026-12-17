package support;

import com.tutorials.springmvc5.bootstrap.BookCatalogInitializer;
import com.tutorials.springmvc5.database.Database;

/**
 * Starts the whole web application (the real {@link BookCatalogInitializer}) on an embedded
 * Tomcat with a storage profile, the way {@code SPRING_PROFILES_ACTIVE=jpa DB=mysql make run}
 * would.
 *
 * <p>Spring reads {@code spring.profiles.active} and {@code db} while the contexts start, so the
 * system properties are set just for the start and restored afterwards: other test classes in
 * the same JVM keep seeing the default (in-memory) setup.
 *
 * @author Animesh Kumar Dubey
 */
public final class ProfiledServer {

    private ProfiledServer() {
    }

    /**
     * @param profile  memory, jdbc or jpa
     * @param database the database for jdbc / jpa
     * @return the running server; close it in {@code @AfterAll} / try-with-resources
     */
    public static EmbeddedTomcat start(String profile, Database database) {
        String oldProfiles = System.getProperty("spring.profiles.active");
        String oldDb = System.getProperty("db");
        System.setProperty("spring.profiles.active", profile);
        System.setProperty("db", database.key());
        try {
            return EmbeddedTomcat.start(BookCatalogInitializer.class);
        } finally {
            restore("spring.profiles.active", oldProfiles);
            restore("db", oldDb);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
