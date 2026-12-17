package com.tutorials.springmvc7.database;

/**
 * The Spring profiles that choose where books are stored.
 *
 * <table>
 *   <caption>Storage profiles</caption>
 *   <tr><th>Profile</th><th>Repository</th><th>Needs</th></tr>
 *   <tr><td>{@code memory} (default)</td><td>{@code catalog.BookRepository} (a map)</td><td>nothing</td></tr>
 *   <tr><td>{@code jdbc}</td><td>{@code JdbcBookRepository} (JdbcTemplate)</td><td>a DataSource</td></tr>
 *   <tr><td>{@code jpa}</td><td>{@code JpaBookRepository} (Hibernate 7)</td><td>a DataSource</td></tr>
 * </table>
 *
 * <p>Activate one with {@code -Dspring.profiles.active=jdbc} or the environment variable
 * {@code SPRING_PROFILES_ACTIVE=jdbc}; plain Spring (no Boot) reads both. Which database the
 * {@code jdbc} and {@code jpa} profiles talk to is a separate setting, {@code db} / {@code DB}
 * (see {@link Database}).
 *
 * <p>Why {@code "!jdbc & !jpa"} and not just {@code "memory"}: when no profile is active Spring
 * uses the profile named {@code default}, so a bean marked {@code @Profile("memory")} would
 * silently disappear and every existing test would fail. The expression (Spring 5.1+) means "use
 * the in-memory store unless a database profile was chosen", so {@code memory} is the default
 * and can still be named explicitly.
 *
 * @author Animesh Kumar Dubey
 */
public final class StorageProfiles {

    /** The in-memory map (the default). */
    public static final String MEMORY = "memory";

    /** Spring JDBC: {@code NamedParameterJdbcTemplate} and SQL written by hand. */
    public static final String JDBC = "jdbc";

    /** JPA with Hibernate: an entity class and an {@code EntityManager}. */
    public static final String JPA = "jpa";

    /** Profile expression for the in-memory beans: active whenever no database profile is. */
    public static final String MEMORY_IS_DEFAULT = "!" + JDBC + " & !" + JPA;

    private StorageProfiles() {
    }
}
