package com.tutorials.hibernate5.bootstrapping;

import com.tutorials.hibernate5.model.Author;
import com.tutorials.hibernate5.support.Db;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.Schema;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.persistence.metamodel.EntityType;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Transaction;
import org.hibernate.Version;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.engine.jdbc.spi.JdbcServices;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.tool.hbm2ddl.SchemaExport;
import org.hibernate.tool.schema.TargetType;

/**
 * Lesson 1: from configuration to a working {@link SessionFactory}, two ways, plus dialects,
 * schema management and switching databases.
 *
 * <ol>
 *   <li><b>{@code hibernate.cfg.xml} + {@link Configuration}</b>: the classic API. Settings and
 *       mapped classes live in an XML file on the class path.</li>
 *   <li><b>{@link StandardServiceRegistryBuilder} + {@link MetadataSources}</b>: the "native
 *       bootstrap" that {@code Configuration} itself uses underneath since 5.0. Three explicit
 *       steps: services (connection, dialect, transactions), metadata (the mapping model), then
 *       the factory. Use it when settings come from code or your own config files.</li>
 * </ol>
 * A third way, JPA's {@code Persistence.createEntityManagerFactory} with
 * {@code META-INF/persistence.xml}, gives an {@code EntityManagerFactory} that unwraps to the
 * same SessionFactory. Since 5.2 a {@code SessionFactory} is itself an
 * {@code EntityManagerFactory} and a {@code Session} an {@code EntityManager}.
 *
 * <p><b>SessionFactory vs Session.</b> The factory is immutable, thread-safe and expensive (it
 * parses every mapping and opens the connection pool): build one per database at start-up. A
 * {@code Session} is cheap, not thread-safe, and holds the persistence context of one unit of
 * work: open, use, close.
 *
 * <p><b>Dialects.</b> Hibernate 5 has one dialect class per database version. 5.6 can resolve
 * one from the JDBC metadata, but only for versions it knew at release, and the usual practice
 * in 5 code is to set {@code hibernate.dialect} explicitly. The demo shows both. Hibernate 6
 * replaced the versioned classes with one dialect per database.
 *
 * <p><b>Schema management</b> ({@code hibernate.hbm2ddl.auto}): {@code none} (the default),
 * {@code create}, {@code create-drop}, {@code create-only}, {@code drop}, {@code update} and
 * {@code validate}. Only {@code validate} and {@code none} belong in production; let a migration
 * tool (Flyway, Liquibase) change real schemas. From code, Hibernate 5 offers the tool classes
 * {@link SchemaExport} (shown here, it can write the DDL as a script), {@code SchemaUpdate} and
 * {@code SchemaValidator}; Hibernate 6.2 added {@code SessionFactory.getSchemaManager()}.
 *
 * @author Animesh Kumar Dubey
 */
public final class BootstrappingLesson {

    private BootstrappingLesson() {
    }

    /**
     * Way 1: {@code hibernate.cfg.xml} read by {@link Configuration}. On a real database the
     * URL, credentials and dialect from the XML are overridden in code, the usual way to keep
     * one file for every environment.
     *
     * @param db the database to connect to
     * @return a new SessionFactory (close it)
     */
    public static SessionFactory fromXml(Db db) {
        db.ensureNamespace();
        Configuration configuration = new Configuration().configure(); // reads /hibernate.cfg.xml
        if (db != Db.H2) {
            configuration.setProperty(AvailableSettings.URL, db.url("bootstrap_xml"));
            configuration.setProperty(AvailableSettings.USER, db.user());
            configuration.setProperty(AvailableSettings.PASS, db.password());
            configuration.setProperty(AvailableSettings.DIALECT, db.dialect());
        }
        return configuration.buildSessionFactory();
    }

    /**
     * Way 2: the native bootstrap, every setting in code, with the dialect set explicitly.
     *
     * @param db the database to connect to
     * @param h2Name H2 database name (ignored on real databases)
     * @param schemaAction value for {@code hibernate.hbm2ddl.auto}
     * @return a new SessionFactory (close it)
     */
    public static SessionFactory programmatic(Db db, String h2Name, String schemaAction) {
        db.ensureNamespace();
        StandardServiceRegistry registry = registry(db, h2Name, true)
                .applySetting(AvailableSettings.HBM2DDL_AUTO, schemaAction)
                .build();
        try {
            return metadata(registry).buildSessionFactory();
        } catch (RuntimeException e) {
            StandardServiceRegistryBuilder.destroy(registry);
            throw e;
        }
    }

    /**
     * The dialect Hibernate 5.6 resolves by itself when {@code hibernate.dialect} is not set: it
     * asks the JDBC driver for the database product and version.
     *
     * @param db the database
     * @return the simple class name of the resolved dialect
     */
    public static String resolvedDialect(Db db) {
        db.ensureNamespace();
        StandardServiceRegistry registry = registry(db, "bootstrap_resolve", false).build();
        try {
            return registry.getService(JdbcServices.class).getDialect().getClass().getSimpleName();
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }

    /**
     * The DDL Hibernate would run for the mapping, written as a script by {@link SchemaExport}
     * instead of being executed.
     *
     * @param db the database whose dialect decides the SQL
     * @return the statements, one per element
     */
    public static List<String> ddlScript(Db db) {
        db.ensureNamespace();
        StandardServiceRegistry registry = registry(db, "bootstrap_ddl", true).build();
        try {
            Path script = Files.createTempFile("hibernate5-schema", ".sql");
            try {
                new SchemaExport()
                        .setOutputFile(script.toString())
                        .setDelimiter(";")
                        .setFormat(false)
                        .createOnly(EnumSet.of(TargetType.SCRIPT), metadata(registry));
                return Files.readAllLines(script).stream().map(String::trim).filter(line -> !line.isEmpty())
                        .collect(Collectors.toList());
            } finally {
                Files.deleteIfExists(script);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }

    private static StandardServiceRegistryBuilder registry(Db db, String h2Name, boolean setDialect) {
        StandardServiceRegistryBuilder builder = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.URL, db.url(h2Name))
                .applySetting(AvailableSettings.USER, db.user())
                .applySetting(AvailableSettings.PASS, db.password())
                .applySetting(AvailableSettings.POOL_SIZE, 2)
                .applySetting(AvailableSettings.USE_SECOND_LEVEL_CACHE, false);
        if (setDialect) {
            builder.applySetting(AvailableSettings.DIALECT, db.dialect());
        }
        return builder;
    }

    private static Metadata metadata(StandardServiceRegistry registry) {
        MetadataSources sources = new MetadataSources(registry);
        Library.ENTITIES.forEach(sources::addAnnotatedClass);
        return sources.buildMetadata();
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
     * @return its simple class name, e.g. {@code PostgreSQL10Dialect}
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
        Long id = inTransaction(factory, session -> {
            Author author = new Author("Jane Austen", LocalDate.of(1775, 12, 16));
            session.persist(author);
            return author.getId();
        });
        return inTransaction(factory, session -> session.find(Author.class, id).getName());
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
     * The unit of work every Hibernate 5 program writes by hand (6 added
     * {@code SessionFactory.fromTransaction}): open, begin, commit or roll back, close.
     *
     * @param factory an open factory
     * @param work what to do in the transaction
     * @param <T> result type
     * @return what the work returned
     */
    public static <T> T inTransaction(SessionFactory factory, Function<Session, T> work) {
        try (Session session = factory.openSession()) {
            Transaction tx = session.beginTransaction();
            try {
                T result = work.apply(session);
                tx.commit();
                return result;
            } catch (RuntimeException | Error e) { // an Error too: the half-done work must not survive
                if (tx.getStatus().canRollback()) {
                    tx.rollback();
                }
                throw e;
            }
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
            out.println("dialect: " + dialect(factory) + " (hibernate.dialect set explicitly)");
            out.println("round trip: saved and re-read '" + roundTrip(factory) + "'");
        }

        out.println("-- way 2: StandardServiceRegistryBuilder + MetadataSources");
        try (SessionFactory factory = programmatic(db, "bootstrap_native", "create-drop")) {
            out.println("entities: " + entityNames(factory));
            out.println("dialect: " + dialect(factory));
            out.println("round trip: saved and re-read '" + roundTrip(factory) + "'");
            out.println("-- schema management");
            out.println("hbm2ddl.auto=create-drop created: " + inTransaction(factory, Schema::tables));
            out.println("SessionFactory open: " + factory.isOpen() + " (one per database, thread-safe)");
        }

        out.println("-- dialects");
        out.println("without hibernate.dialect, 5.6 resolves: " + resolvedDialect(db)
                + " (from JDBC metadata, newest class it knows for this version)");
        List<String> ddl = ddlScript(db);
        out.println("SchemaExport script: " + ddl.size() + " statements, e.g.");
        ddl.stream().filter(line -> line.startsWith("create table book ")).forEach(line -> out.println("  " + line));
        out.println("hbm2ddl.auto=validate on an empty schema -> " + validateEmptySchema(db));
        out.println("Session: one per unit of work, never shared between threads");
    }

    /** @return "5.6" for Hibernate 5.6.x: the minor version, so patch upgrades do not change the output */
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
