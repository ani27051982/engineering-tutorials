package com.tutorials.springmvc6.database.jdbc;

import com.tutorials.springmvc6.catalog.BookStore;
import com.tutorials.springmvc6.database.DataSourceConfig;
import com.tutorials.springmvc6.database.Database;
import com.tutorials.springmvc6.database.StorageProfiles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.DataSourceInitializer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.sql.Statement;

/**
 * Profile {@code jdbc}: Spring JDBC wired by hand on top of {@link DataSourceConfig}.
 *
 * <ul>
 *   <li>{@link NamedParameterJdbcTemplate}: SQL with {@code :name} parameters, connections and
 *       exceptions handled by Spring (every {@code SQLException} becomes a
 *       {@code DataAccessException}).</li>
 *   <li>{@link DataSourceTransactionManager} + {@code @EnableTransactionManagement}: the
 *       {@code @Transactional} methods of {@link JdbcBookRepository} run on one connection with
 *       auto-commit off, committed or rolled back as a unit.</li>
 *   <li>{@link DataSourceInitializer}: runs the per-database DDL from {@link Database} when the
 *       context starts.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Configuration
@Profile(StorageProfiles.JDBC)
@EnableTransactionManagement
@Import(DataSourceConfig.class)
public class JdbcConfig {

    /**
     * @param dataSource the pool
     * @return the template; thread-safe, so one instance serves every request
     */
    @Bean
    public NamedParameterJdbcTemplate namedParameterJdbcTemplate(DataSource dataSource) {
        return new NamedParameterJdbcTemplate(dataSource);
    }

    /**
     * The bean name {@code transactionManager} is the one {@code @Transactional} looks for.
     *
     * @param dataSource the pool whose connections it manages
     * @return local JDBC transactions
     */
    @Bean
    public PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }

    /**
     * Creates the {@code books} table at start-up. The populator is a lambda over a plain
     * {@code Statement}, because the DDL lives in {@link Database} next to the other per-database
     * differences (a script file per database, run by {@code ResourceDatabasePopulator}, is the
     * usual alternative).
     *
     * @param dataSource the pool
     * @param database   which DDL dialect to run
     * @return the initializer, run once in its {@code afterPropertiesSet}
     */
    @Bean
    public DataSourceInitializer schemaInitializer(DataSource dataSource, Database database) {
        DataSourceInitializer initializer = new DataSourceInitializer();
        initializer.setDataSource(dataSource);
        initializer.setDatabasePopulator(connection -> {
            try (Statement statement = connection.createStatement()) {
                for (String sql : database.schemaStatements()) {
                    statement.execute(sql);
                }
            }
        });
        return initializer;
    }

    /**
     * Declared as the interface: {@code @Transactional} makes Spring wrap the object in a JDK
     * proxy that implements {@link BookStore}, not a subclass of the concrete class.
     * (Spring 6.1 also added {@code JdbcClient}, a fluent API over the same template; this
     * tutorial sticks to the template, which every Spring version has.)
     *
     * @param jdbc the template
     * @return the JDBC repository
     */
    @Bean
    public BookStore bookRepository(NamedParameterJdbcTemplate jdbc) {
        return new JdbcBookRepository(jdbc);
    }
}
