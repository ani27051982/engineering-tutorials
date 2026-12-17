package com.tutorials.hibernate7.support;

import com.tutorials.hibernate7.model.Author;
import com.tutorials.hibernate7.model.Book;
import com.tutorials.hibernate7.model.BookDetail;
import com.tutorials.hibernate7.model.Publisher;
import com.tutorials.hibernate7.model.Tag;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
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
 *   <li>{@code jakarta.persistence.nonJtaDataSource}: a {@link CountingDataSource} for the
 *       database chosen by {@link Db#current()} (Hibernate 6.5+ prefers the standard
 *       {@code jakarta.persistence.*} names over the older {@code hibernate.connection.*});</li>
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

    /** Strong reference: java.util.logging forgets the level of a logger nobody holds. */
    private static final Logger HIBERNATE_LOG = Logger.getLogger("org.hibernate");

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
     */
    public static void quietLogs() {
        HIBERNATE_LOG.setLevel(Level.WARNING);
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
        settings.put(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, dataSource);
        settings.put(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        settings.put(AvailableSettings.GENERATE_STATISTICS, true);
        // hibernate-jcache is on the class path for lesson 9, and Hibernate then switches the
        // second-level cache on by itself for every @Cacheable entity. Off by default, so the
        // statement counts of the other lessons are not hidden by cache hits.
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
     * the session either way. Hibernate has had this built in since 6
     * ({@code SessionFactory.inTransaction}); JPA 3.2 added the same as
     * {@code EntityManagerFactory.runInTransaction}.
     *
     * @param work what to do
     */
    public void inTransaction(Consumer<Session> work) {
        sessionFactory.inTransaction(work);
    }

    /**
     * Like {@link #inTransaction} but returns a value.
     *
     * @param work what to do
     * @param <T> result type
     * @return what the work returned
     */
    public <T> T fromTransaction(Function<Session, T> work) {
        return sessionFactory.fromTransaction(work);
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
