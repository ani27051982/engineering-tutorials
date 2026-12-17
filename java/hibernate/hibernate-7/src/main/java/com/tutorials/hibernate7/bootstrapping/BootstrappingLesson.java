package com.tutorials.hibernate7.bootstrapping;

import com.tutorials.hibernate7.model.Author;
import com.tutorials.hibernate7.support.Db;
import com.tutorials.hibernate7.support.Library;
import com.tutorials.hibernate7.support.Schema;
import jakarta.persistence.metamodel.EntityType;
import java.io.PrintStream;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;
import org.hibernate.SessionFactory;
import org.hibernate.Version;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.jpa.HibernatePersistenceConfiguration;
import org.hibernate.tool.schema.Action;

/**
 * Lesson 1: from configuration to a working {@link SessionFactory}, two ways, plus schema
 * management and switching databases.
 *
 * <ol>
 *   <li><b>{@code hibernate.cfg.xml} + {@link Configuration}</b>: the classic API. Settings and
 *       mapped classes live in an XML file on the class path.</li>
 *   <li><b>{@link StandardServiceRegistryBuilder} + {@link MetadataSources}</b>: the "native
 *       bootstrap" that {@code Configuration} itself uses underneath. Three explicit steps:
 *       services (connection, dialect, transactions), metadata (the mapping model), then the
 *       factory. Use it when settings come from code or your own config files.</li>
 * </ol>
 * Hibernate 7 adds a third way from Jakarta Persistence 3.2:
 * <ol start="3">
 *   <li><b>{@link HibernatePersistenceConfiguration}</b>: Hibernate's subclass of JPA 3.2's
 *       {@code PersistenceConfiguration}, a typed builder (jdbcUrl, managedClasses,
 *       schemaToolingAction ...) whose {@code createEntityManagerFactory()} returns a
 *       {@link SessionFactory}. No XML, and the standard API for it.</li>
 * </ol>
 * JPA's classic {@code Persistence.createEntityManagerFactory} with
 * {@code META-INF/persistence.xml} still works too and unwraps to the same SessionFactory.
 *
 * <p><b>SessionFactory vs Session.</b> The factory is immutable, thread-safe and expensive (it
 * parses every mapping and opens the connection pool): build one per database at start-up. A
 * {@code Session} is cheap, not thread-safe, and holds the persistence context of one unit of
 * work: open, use, close.
 *
 * <p><b>Schema management</b> ({@code hibernate.hbm2ddl.auto}): {@code none} (the default),
 * {@code create}, {@code create-drop}, {@code create-only}, {@code drop}, {@code update} and
 * {@code validate}. Only {@code validate} and {@code none} belong in production; let a migration
 * tool (Flyway, Liquibase) change real schemas. Hibernate 6.2 added
 * {@code SessionFactory.getSchemaManager()} to create, drop, validate or truncate from code, and
 * JPA 3.2 standardised it as {@code jakarta.persistence.SchemaManager}.
 *
 * @author Animesh Kumar Dubey
 */
public final class BootstrappingLesson {

    private BootstrappingLesson() {
    }

    /**
     * Way 1: {@code hibernate.cfg.xml} read by {@link Configuration}. On a real database the
     * URL and credentials from the XML are overridden in code, the usual way to keep one file
     * for every environment.
     *
     * @param db the database to connect to
     * @return a new SessionFactory (close it)
     */
    public static SessionFactory fromXml(Db db) {
        db.ensureNamespace();
        Configuration configuration = new Configuration().configure(); // reads /hibernate.cfg.xml
        if (db != Db.H2) {
            configuration.setProperty(AvailableSettings.JAKARTA_JDBC_URL, db.url("bootstrap_xml"));
            configuration.setProperty(AvailableSettings.JAKARTA_JDBC_USER, db.user());
            configuration.setProperty(AvailableSettings.JAKARTA_JDBC_PASSWORD, db.password());
        }
        return configuration.buildSessionFactory();
    }

    /**
     * Way 2: the native bootstrap, every setting in code.
     *
     * @param db the database to connect to
     * @param h2Name H2 database name (ignored on real databases)
     * @param schemaAction value for {@code hibernate.hbm2ddl.auto}
     * @return a new SessionFactory (close it)
     */
    public static SessionFactory programmatic(Db db, String h2Name, String schemaAction) {
        db.ensureNamespace();
        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, db.url(h2Name))
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, db.user())
                .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, db.password())
                .applySetting(AvailableSettings.POOL_SIZE, 2)
                .applySetting(AvailableSettings.HBM2DDL_AUTO, schemaAction)
                .applySetting(AvailableSettings.USE_SECOND_LEVEL_CACHE, false)
                .build();
        try {
            MetadataSources sources = new MetadataSources(registry);
            Library.ENTITIES.forEach(sources::addAnnotatedClass);
            return sources.buildMetadata().buildSessionFactory();
        } catch (RuntimeException e) {
            StandardServiceRegistryBuilder.destroy(registry);
            throw e;
        }
    }

    /**
     * Way 3 (new in Hibernate 7): JPA 3.2's programmatic configuration.
     *
     * @param db the database to connect to
     * @return a new SessionFactory (close it)
     */
    public static SessionFactory fromPersistenceConfiguration(Db db) {
        db.ensureNamespace();
        HibernatePersistenceConfiguration configuration = new HibernatePersistenceConfiguration("Library")
                .managedClasses(Library.ENTITIES)
                .jdbcUrl(db.url("bootstrap_jpa32"))
                .jdbcCredentials(db.user(), db.password())
                .jdbcPoolSize(2)
                .schemaToolingAction(Action.CREATE_DROP);
        // Anything without a typed method goes in as a plain property.
        configuration.property(AvailableSettings.USE_SECOND_LEVEL_CACHE, false);
        return configuration.createEntityManagerFactory();
    }

    /**
     * Names of the mapped entities, sorted.
     *
     * @param factory an open factory
     * @return entity names
     */
    public static List<String> entityNames(SessionFactory factory) {
        return factory.getMetamodel().getEntities().stream().map(EntityType::getName).sorted()
                .collect(Collectors.toList());
    }

    /**
     * The dialect Hibernate is using.
     *
     * @param factory an open factory
     * @return its simple class name, e.g. {@code PostgreSQLDialect}
     */
    public static String dialect(SessionFactory factory) {
        return factory.unwrap(SessionFactoryImplementor.class).getJdbcServices().getDialect().getClass()
                .getSimpleName();
    }

    /**
     * Saves one author and reads it back in a second session: proof the factory works.
     *
     * @param factory an open factory
     * @return the name read back
     */
    public static String roundTrip(SessionFactory factory) {
        Long id = factory.fromTransaction(session -> {
            Author author = new Author("Jane Austen", LocalDate.of(1775, 12, 16));
            session.persist(author);
            return author.getId();
        });
        return factory.fromTransaction(session -> session.find(Author.class, id).getName());
    }

    /**
     * Builds a factory with {@code validate} against a database without tables.
     *
     * @param db the database
     * @return the error message Hibernate gives
     */
    public static String validateEmptySchema(Db db) {
        try (SessionFactory factory = programmatic(db, "bootstrap_validate", "validate")) {
            return "validate passed: " + dialect(factory);
        } catch (RuntimeException e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        Library.quietLogs();
        Db db = Db.current();
        out.println("== Lesson 1: bootstrapping a SessionFactory (Hibernate " + majorMinor() + ") ==");
        out.println("database: " + db.key() + " (switch with DB=postgresql|mysql|oracle|sqlserver or -Ddb=...)");

        out.println("-- way 1: hibernate.cfg.xml + Configuration");
        try (SessionFactory factory = fromXml(db)) {
            out.println("entities: " + entityNames(factory));
            out.println("dialect: " + dialect(factory) + " (detected from JDBC metadata; hibernate.dialect not set)");
            out.println("round trip: saved and re-read '" + roundTrip(factory) + "'");
        }

        out.println("-- way 2: StandardServiceRegistryBuilder + MetadataSources");
        try (SessionFactory factory = programmatic(db, "bootstrap_native", "create-drop")) {
            out.println("entities: " + entityNames(factory));
            out.println("dialect: " + dialect(factory));
            out.println("round trip: saved and re-read '" + roundTrip(factory) + "'");

            out.println("-- schema management");
            out.println("hbm2ddl.auto=create-drop created: "
                    + factory.fromTransaction(Schema::tables));
            // SchemaManager (Hibernate 6.2+, standard since JPA 3.2): schema actions from code.
            factory.getSchemaManager().truncate();
            long left = factory.fromTransaction(session ->
                    session.createSelectionQuery("select count(*) from Author", Long.class).getSingleResult());
            out.println("after getSchemaManager().truncate(): " + left + " authors");
            out.println("SessionFactory open: " + factory.isOpen() + " (one per database, thread-safe)");
        }

        out.println("-- way 3 (Hibernate 7, JPA 3.2): HibernatePersistenceConfiguration");
        try (SessionFactory factory = fromPersistenceConfiguration(db)) {
            out.println("entities: " + entityNames(factory));
            out.println("round trip: saved and re-read '" + roundTrip(factory) + "'");
        }
        out.println("hbm2ddl.auto=validate on an empty schema -> " + validateEmptySchema(db));
        out.println("Session: one per unit of work, never shared between threads");
    }

    /** @return "7.4" for Hibernate 7.4.x: the minor version, so patch upgrades do not change the output */
    static String majorMinor() {
        String[] parts = Version.getVersionString().split("\\.");
        return parts[0] + "." + parts[1];
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
