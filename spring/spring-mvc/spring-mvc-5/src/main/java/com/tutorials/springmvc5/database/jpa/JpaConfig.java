package com.tutorials.springmvc5.database.jpa;

import com.tutorials.springmvc5.catalog.BookRepository;
import com.tutorials.springmvc5.database.DataSourceConfig;
import com.tutorials.springmvc5.database.Database;
import com.tutorials.springmvc5.database.StorageProfiles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.annotation.PersistenceExceptionTranslationPostProcessor;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.persistence.EntityManagerFactory;
import javax.sql.DataSource;
import java.util.Properties;

/**
 * Profile {@code jpa}: JPA with Hibernate 5.6, wired by hand (what Spring Boot's
 * {@code HibernateJpaConfiguration} does for you).
 *
 * <ol>
 *   <li>{@link LocalContainerEntityManagerFactoryBean}: builds the JPA
 *       {@link EntityManagerFactory} from OUR pooled DataSource, scanning a package for
 *       {@code @Entity} classes, so no {@code persistence.xml} is needed.</li>
 *   <li>{@link HibernateJpaVendorAdapter}: tells Spring the JPA provider is Hibernate and fills in
 *       Hibernate-specific defaults.</li>
 *   <li>{@link JpaTransactionManager}: begins and commits transactions on the EntityManager AND
 *       its JDBC connection. Do not use a {@code DataSourceTransactionManager} with JPA.</li>
 *   <li>{@code @EnableTransactionManagement}: makes {@code @Transactional} work.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
@Configuration
@Profile(StorageProfiles.JPA)
@EnableTransactionManagement
@Import(DataSourceConfig.class)
public class JpaConfig {

    /**
     * @param dataSource the HikariCP pool
     * @param database   the selected database, for the dialect
     * @return the factory bean; Spring exposes the {@link EntityManagerFactory} it creates
     */
    @Bean
    public LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource, Database database) {
        LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(dataSource);
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setPackagesToScan(BookEntity.class.getPackage().getName());
        Properties jpa = new Properties();
        // Hibernate 5 needs to know the SQL flavour; the per-database class is in Database.
        jpa.setProperty("hibernate.dialect", database.hibernateDialect());
        // SQL Server: NVARCHAR columns, or every character outside its code page becomes "?".
        jpa.setProperty("hibernate.use_nationalized_character_data", String.valueOf(database.needsNationalText()));
        // Standard JPA property: drop and recreate the tables of the scanned entities at start-up,
        // from the mapping. Fine for a tutorial and tests; production uses "none" or "validate"
        // and a migration tool (Flyway, Liquibase). Same as hibernate.hbm2ddl.auto=create.
        jpa.setProperty("javax.persistence.schema-generation.database.action", "drop-and-create");
        factory.setJpaProperties(jpa);
        return factory;
    }

    /**
     * @param entityManagerFactory the JPA factory
     * @return transactions for {@code @Transactional}
     */
    @Bean
    public PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
        return new JpaTransactionManager(entityManagerFactory);
    }

    /**
     * Translates provider exceptions thrown by {@code @Repository} beans into Spring's
     * {@code DataAccessException}s (Boot registers it automatically). {@code static}: it is a
     * bean post-processor and must exist before the other beans of this class are created.
     *
     * @return the post-processor
     */
    @Bean
    public static PersistenceExceptionTranslationPostProcessor exceptionTranslation() {
        return new PersistenceExceptionTranslationPostProcessor();
    }

    /**
     * @return the JPA repository; its {@code @PersistenceContext} field is filled in by Spring
     */
    @Bean
    public BookRepository bookRepository() {
        return new JpaBookRepository();
    }
}
