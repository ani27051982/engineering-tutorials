package com.tutorials.hibernate5.support;

import com.tutorials.hibernate5.model.Author;
import com.tutorials.hibernate5.model.Book;
import com.tutorials.hibernate5.model.BookDetail;
import com.tutorials.hibernate5.model.Publisher;
import com.tutorials.hibernate5.model.Tag;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Transaction;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.stat.Statistics;

/**
 * One SessionFactory over the Library entities, as every lesson after the first uses it.
 *
 * <p>It is built the "native" way shown in lesson 1 ({@link StandardServiceRegistryBuilder} and
 * {@link MetadataSources}) with the settings every lesson shares:
 * <ul>
 *   <li>{@code hibernate.connection.datasource}: a {@link CountingDataSource} for the database
 *       chosen by {@link Db#current()}. With the native bootstrap Hibernate 5 reads only the
 *       {@code hibernate.connection.*} names; the {@code javax.persistence.*} ones are honoured
 *       when you bootstrap through JPA ({@code Persistence.createEntityManagerFactory});</li>
 *   <li>{@code hibernate.dialect}: the class from {@link Db#dialect()} (see there why
 *       Hibernate 5 code sets it);</li>
 *   <li>{@code hibernate.hbm2ddl.auto=create-drop}: drop and create the tables at start, drop them
 *       at {@link #close()}, so every lesson starts from an empty schema and leaves nothing
 *       behind;</li>
 *   <li>{@code hibernate.generate_statistics=true}: the counters the lessons print. Statistics
 *       cost a little on every operation, so keep them off in production unless you export
 *       them;</li>
 *   <li>{@code hibernate.cache.use_second_level_cache=false}: only lesson 9 turns it on.</li>
 * </ul>
 * A lesson adds its own settings (batch size, cache, ...) through {@link #open(String, Map)}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Library implements AutoCloseable {

    /** Every entity class of the running example. */
    public static final List<Class<?>> ENTITIES =
            List.of(Publisher.class, Author.class, Book.class, BookDetail.class, Tag.class);

    /** Strong references: java.util.logging forgets the level of a logger nobody holds. */
    private static final Logger HIBERNATE_LOG = Logger.getLogger("org.hibernate");
    private static final Logger SCHEMA_TOOL_LOG =
            Logger.getLogger("org.hibernate.tool.schema.internal.ExceptionHandlerLoggedImpl");
    private static final Logger SQL_WARNING_LOG = Logger.getLogger("org.hibernate.engine.jdbc.spi.SqlExceptionHelper");

    private final Db db;
    private final CountingDataSource dataSource;
    private final SessionFactory sessionFactory;

    private Library(Db db, CountingDataSource dataSource, SessionFactory sessionFactory) {
        this.db = db;
        this.dataSource = dataSource;
        this.sessionFactory = sessionFactory;
    }

    /**
     * Hibernate logs its version and connection details at INFO on every start; the demos keep
     * only warnings, so what they print stays readable. Warnings (deprecations, bad settings)
     * still reach the console.
     *
     * <p>Two Hibernate 5 warnings are silenced too. create-drop first drops the tables, which do
     * not exist yet on a fresh namespace: the MySQL, Oracle and SQL Server dialects of 5 have no
     * "if exists" for every statement, so each failed DROP is logged with a stack trace, and
     * PostgreSQL's "does not exist, skipping" notices arrive as JDBC warnings. Both are harmless;
     * a CREATE that really fails still breaks the first query of the lesson. SQL errors are
     * logged at SEVERE and stay visible.
     */
    public static void quietLogs() {
        HIBERNATE_LOG.setLevel(Level.WARNING);
        SCHEMA_TOOL_LOG.setLevel(Level.SEVERE);
        SQL_WARNING_LOG.setLevel(Level.SEVERE);
    }

    /**
     * Opens a Library with the shared settings only.
     *
     * @param name lesson name, used as the H2 database name
     * @return the open library
     */
    public static Library open(String name) {
        return open(name, Map.of());
    }

    /**
     * Opens a Library with extra settings.
     *
     * @param name lesson name, used as the H2 database name
     * @param extraSettings settings added after (and overriding) the shared ones
     * @return the open library; close it to drop the tables
     */
    public static Library open(String name, Map<String, Object> extraSettings) {
        quietLogs();
        Db db = Db.current();
        db.ensureNamespace();
        CountingDataSource dataSource = new CountingDataSource(db.url(name), db.user(), db.password());
        Map<String, Object> settings = new HashMap<>();
        settings.put(AvailableSettings.DATASOURCE, dataSource);
        settings.put(AvailableSettings.DIALECT, db.dialect());
        settings.put(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        settings.put(AvailableSettings.GENERATE_STATISTICS, true);
        // hibernate-jcache is on the class path for lesson 9. Since 5.3 Hibernate then picks the
        // JCache region factory by itself and caches every @Cacheable entity (6 and 7 do the
        // same). Off by default, so the statement counts of the other lessons are not hidden by
        // cache hits.
        settings.put(AvailableSettings.USE_SECOND_LEVEL_CACHE, false);
        settings.putAll(extraSettings);
        StandardServiceRegistry registry = new StandardServiceRegistryBuilder().applySettings(settings).build();
        try {
            MetadataSources sources = new MetadataSources(registry);
            ENTITIES.forEach(sources::addAnnotatedClass);
            return new Library(db, dataSource, sources.buildMetadata().buildSessionFactory());
        } catch (RuntimeException e) {
            // A failed build leaves the registry (and its connections) open unless destroyed here.
            StandardServiceRegistryBuilder.destroy(registry);
            dataSource.close();
            throw e;
        }
    }

    /** @return the database this library runs on */
    public Db db() {
        return db;
    }

    /** @return the SessionFactory: thread-safe, expensive, one per database per application */
    public SessionFactory sessionFactory() {
        return sessionFactory;
    }

    /** @return Hibernate's statistics (statements, loads, fetches, cache hits ...) */
    public Statistics statistics() {
        return sessionFactory.getStatistics();
    }

    /** @return the JDBC-level counters (executions, batches) */
    public CountingDataSource jdbc() {
        return dataSource;
    }

    /** @return the simple class name of the dialect Hibernate chose */
    public String dialectName() {
        return sessionFactory.unwrap(SessionFactoryImplementor.class).getJdbcServices().getDialect()
                .getClass().getSimpleName();
    }

    /** Clears Hibernate's statistics and the JDBC counters before a measurement. */
    public void resetCounters() {
        statistics().clear();
        dataSource.reset();
    }

    /** @return SQL statements prepared since the last {@link #resetCounters()} */
    public long statements() {
        return statistics().getPrepareStatementCount();
    }

    /**
     * Runs work in a new session and transaction: commit on success, rollback on exception, close
     * the session either way. Hibernate 6 added this to the API ({@code SessionFactory.inTransaction});
     * in Hibernate 5 you spell it out, as {@link #fromTransaction} does.
     *
     * @param work what to do
     */
    public void inTransaction(Consumer<Session> work) {
        fromTransaction(session -> {
            work.accept(session);
            return null;
        });
    }

    /**
     * Like {@link #inTransaction} but returns a value.
     *
     * @param work what to do
     * @param <T> result type
     * @return what the work returned
     */
    public <T> T fromTransaction(Function<Session, T> work) {
        // Session is AutoCloseable since 5.2, so try-with-resources closes it.
        try (Session session = sessionFactory.openSession()) {
            Transaction tx = session.beginTransaction();
            try {
                T result = work.apply(session);
                tx.commit();
                return result;
            } catch (RuntimeException | Error e) { // an Error too: the half-done work must not survive
                // A failed commit may already have ended the transaction; only roll back an
                // active one, or the rollback's own exception would hide the real cause.
                if (tx.getStatus().canRollback()) {
                    tx.rollback();
                }
                throw e;
            }
        }
    }

    /** Closes the SessionFactory (dropping the tables: create-drop) and the connections. */
    @Override
    public void close() {
        try {
            sessionFactory.close();
        } finally {
            dataSource.close();
        }
    }
}
