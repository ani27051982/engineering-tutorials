package com.tutorials.springmvc7.database;

import com.tutorials.springmvc7.catalog.BookStore;
import com.tutorials.springmvc7.catalog.CatalogConfig;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * The part both database profiles share: which {@link Database}, a HikariCP connection pool
 * built by hand, and the seed books.
 *
 * <p>Without Spring Boot nobody creates a {@code DataSource} for you: there is no
 * {@code spring.datasource.url}. This class is what Boot's {@code DataSourceAutoConfiguration}
 * does, written out: read the settings, build a {@link HikariConfig}, return a
 * {@link HikariDataSource}. Spring calls its {@code close()} when the context shuts down (a
 * {@code @Bean} with a public {@code close} method gets it as destroy method automatically), which
 * closes every pooled connection.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration
@Profile({StorageProfiles.JDBC, StorageProfiles.JPA})
public class DataSourceConfig {

    /** This tutorial's schema / database on the shared servers. */
    public static final String NAMESPACE = "t_springmvc7";

    /**
     * @param env Spring's environment: {@code -Ddb=...} wins over the {@code DB} variable
     * @return the selected database, H2 by default
     */
    @Bean
    public Database database(Environment env) {
        return Database.fromName(env.getProperty("db", "h2"));
    }

    /**
     * The connection pool. Before building it, a single throw-away connection creates our
     * namespace, because the pool's own URL may point INTO that namespace (MySQL, SQL Server).
     *
     * @param database the selected database
     * @param env      host, port and credentials
     * @return the pool; closed by Spring on shutdown
     */
    @Bean
    public HikariDataSource dataSource(Database database, Environment env) {
        String user = database.user(env);
        String password = database.password(env);
        if (!database.prepareStatements(NAMESPACE).isEmpty()) {
            // DriverManagerDataSource opens a new physical connection per call: fine for a one-off.
            JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(database.adminUrl(env), user, password));
            database.prepareStatements(NAMESPACE).forEach(admin::execute);
        }
        HikariConfig config = new HikariConfig();
        config.setPoolName("springmvc7-" + database.key());
        config.setDriverClassName(database.driverClassName());
        config.setJdbcUrl(database.url(env, NAMESPACE));
        config.setUsername(user);
        config.setPassword(password);
        // A tutorial needs few connections; Hikari's default of 10 per pool adds up quickly on
        // shared servers when tests open many contexts.
        config.setMaximumPoolSize(4);
        String initSql = database.connectionInitSql(NAMESPACE); // @Nullable: only Oracle has one
        if (initSql != null) {
            config.setConnectionInitSql(initSql);
        }
        return new HikariDataSource(config);
    }

    /**
     * Fills an empty table with {@link CatalogConfig#seed(BookStore)} once every bean is ready, so
     * the database starts with exactly the books (and ids 1 to 5) the in-memory store has.
     *
     * <p>{@link SmartInitializingSingleton} runs after ALL singletons are created: by then the
     * schema exists (JDBC: {@code DataSourceInitializer}, JPA: Hibernate's schema generation)
     * and the repository is wrapped in its transactional proxy, which a {@code @Bean} method
     * body would not see yet.
     *
     * @param repository the JDBC or JPA store
     * @return the seeding callback
     */
    @Bean
    public SmartInitializingSingleton catalogSeeder(BookStore repository) {
        return () -> {
            if (repository.count() == 0) {
                CatalogConfig.seed(repository);
            }
        };
    }
}
