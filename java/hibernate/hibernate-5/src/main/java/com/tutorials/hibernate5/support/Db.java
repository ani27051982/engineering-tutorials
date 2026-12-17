package com.tutorials.hibernate5.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * The databases the lessons run on, and how to reach each one.
 *
 * <p>H2 in memory is the default, so every demo and test runs with nothing installed. Pick a real
 * database with the environment variable {@code DB} or the system property {@code db}
 * ({@code postgresql}, {@code mysql}, {@code oracle} or {@code sqlserver}); host, port and
 * credentials come from the same environment variables CI uses ({@code PG_HOST}, {@code MYSQL_PORT},
 * {@code ORACLE_SERVICE}, {@code MSSQL_PASSWORD}, ...) with the local Docker defaults as fallback.
 *
 * <p>Only three things change per database: the JDBC URL, the driver (found automatically by
 * {@link DriverManager} from the URL prefix), the credentials and the dialect.
 *
 * <p>Dialects in Hibernate 5 are one class per database version ({@code PostgreSQL10Dialect},
 * {@code MySQL8Dialect}, {@code Oracle12cDialect}, {@code SQLServer2016Dialect}, ...). 5.6 can
 * resolve one from the JDBC metadata, but it only knows versions up to its own release and maps
 * anything newer to the last class it has, so Hibernate 5 code usually sets
 * {@code hibernate.dialect} explicitly; {@link #dialect()} gives the class this tutorial uses.
 * Hibernate 6 replaced the versioned classes with one dialect per database that reads the version
 * itself, so the 6 and 7 modules set no dialect.
 *
 * <p>Every real database gets this module's own namespace, {@value #NAMESPACE}, created on first
 * use: a PostgreSQL schema, a MySQL or SQL Server database, an Oracle user (Oracle's schemas are
 * users). The lessons create and drop their tables inside it, so runs can be repeated and other
 * projects sharing the server are not touched.
 *
 * @author Animesh Kumar Dubey
 */
public enum Db {
    /** H2 2.x in memory: one fresh database per name, gone when the JVM exits. */
    H2,
    /** PostgreSQL (tested on 17). */
    POSTGRESQL,
    /** MySQL (tested on 8.4). */
    MYSQL,
    /** Oracle Database (tested on 23ai Free). */
    ORACLE,
    /** Microsoft SQL Server (tested on 2022). */
    SQLSERVER;

    /** The schema / database / user this module owns on a real database server. */
    public static final String NAMESPACE = "t_hibernate5";

    private static final Set<Db> PREPARED = EnumSet.noneOf(Db.class);

    /**
     * The Hibernate 5 dialect class for this database, set as {@code hibernate.dialect}.
     *
     * <p>These are the classes 5.6's own resolver picks for the versions this tutorial is tested
     * on (H2 2.x, PostgreSQL 17, MySQL 8.4, Oracle 23ai, SQL Server 2022): each is the newest
     * class 5.6 has for that database.
     *
     * @return fully qualified dialect class name
     */
    public String dialect() {
        switch (this) {
            case POSTGRESQL:
                return "org.hibernate.dialect.PostgreSQL10Dialect";
            case MYSQL:
                return "org.hibernate.dialect.MySQL8Dialect";
            case ORACLE:
                return "org.hibernate.dialect.Oracle12cDialect";
            case SQLSERVER:
                return "org.hibernate.dialect.SQLServer2016Dialect";
            default:
                return "org.hibernate.dialect.H2Dialect";
        }
    }

    /**
     * The database chosen for this run: system property {@code db}, else environment variable
     * {@code DB}, else H2.
     *
     * @return the selected database
     */
    public static Db current() {
        String chosen = System.getProperty("db");
        if (chosen == null || chosen.isBlank()) {
            chosen = System.getenv("DB");
        }
        return parse(chosen);
    }

    /**
     * Parses a database name; blank means H2.
     *
     * @param name h2, postgresql, mysql, oracle or sqlserver (case-insensitive)
     * @return the database
     * @throws IllegalArgumentException for any other name
     */
    public static Db parse(String name) {
        if (name == null || name.isBlank()) {
            return H2;
        }
        try {
            return valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown database '" + name
                    + "': use h2, postgresql, mysql, oracle or sqlserver", e);
        }
    }

    /** @return the lower-case name used on the command line */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * The JDBC URL the lessons connect to.
     *
     * @param h2Name name of the in-memory database (one per lesson, so lessons never share data);
     *               ignored by the real databases, where the namespace isolates the module
     * @return the URL
     */
    public String url(String h2Name) {
        switch (this) {
            case H2:
                // DB_CLOSE_DELAY=-1 keeps the in-memory database while no connection is open.
                return "jdbc:h2:mem:" + h2Name + ";DB_CLOSE_DELAY=-1";
            case POSTGRESQL:
                // currentSchema puts our tables in our own schema without qualifying every name.
                return "jdbc:postgresql://" + env("PG_HOST", "localhost") + ":" + env("PG_PORT", "5432") + "/"
                        + env("PG_DATABASE", "tutorial") + "?currentSchema=" + NAMESPACE;
            case MYSQL:
                // rewriteBatchedStatements lets Connector/J send a JDBC batch as one multi-row
                // INSERT; without it a batch is still one network round trip per row.
                return "jdbc:mysql://" + env("MYSQL_HOST", "localhost") + ":" + env("MYSQL_PORT", "3306") + "/"
                        + NAMESPACE + "?allowPublicKeyRetrieval=true&rewriteBatchedStatements=true";
            case ORACLE:
                return oracleUrl();
            case SQLSERVER:
                return sqlServerUrl() + ";databaseName=" + NAMESPACE;
            default:
                throw new IllegalStateException(name());
        }
    }

    /** @return the user the lessons connect as (on Oracle the namespace user itself) */
    public String user() {
        switch (this) {
            case H2:
                return "sa";
            case POSTGRESQL:
                return env("PG_USER", "tutorial");
            case MYSQL:
                return env("MYSQL_USER", "root");
            case ORACLE:
                return NAMESPACE;
            case SQLSERVER:
                return env("MSSQL_USER", "sa");
            default:
                throw new IllegalStateException(name());
        }
    }

    /** @return the password for {@link #user()} */
    public String password() {
        switch (this) {
            case H2:
                return "";
            case POSTGRESQL:
                return env("PG_PASSWORD", "tutorial");
            case MYSQL:
                return env("MYSQL_PASSWORD", "tutorial");
            case ORACLE:
                return env("ORACLE_PASSWORD", "tutorial");
            case SQLSERVER:
                return env("MSSQL_PASSWORD", "Tutorial_Pass1");
            default:
                throw new IllegalStateException(name());
        }
    }

    /**
     * Creates this module's namespace if it is missing (once per JVM). Plain JDBC, as an
     * administrator; H2 needs nothing.
     */
    public void ensureNamespace() {
        synchronized (PREPARED) {
            if (this == H2 || PREPARED.contains(this)) {
                return;
            }
            try {
                switch (this) {
                    case POSTGRESQL:
                        admin("jdbc:postgresql://" + env("PG_HOST", "localhost") + ":" + env("PG_PORT", "5432")
                                + "/" + env("PG_DATABASE", "tutorial"), user(), password(),
                                "CREATE SCHEMA IF NOT EXISTS " + NAMESPACE);
                        break;
                    case MYSQL:
                        admin("jdbc:mysql://" + env("MYSQL_HOST", "localhost") + ":" + env("MYSQL_PORT", "3306")
                                + "/?allowPublicKeyRetrieval=true", user(), password(),
                                "CREATE DATABASE IF NOT EXISTS " + NAMESPACE);
                        break;
                    case ORACLE:
                        // 23ai understands IF NOT EXISTS; the grants are idempotent.
                        admin(oracleUrl(), env("ORACLE_USER", "system"), env("ORACLE_PASSWORD", "tutorial"),
                                "CREATE USER IF NOT EXISTS " + NAMESPACE + " IDENTIFIED BY \"" + password()
                                        + "\" QUOTA UNLIMITED ON USERS",
                                "GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE, CREATE VIEW TO " + NAMESPACE);
                        break;
                    case SQLSERVER:
                        admin(sqlServerUrl(), user(), password(),
                                "IF DB_ID('" + NAMESPACE + "') IS NULL CREATE DATABASE " + NAMESPACE);
                        break;
                    default:
                        break;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("cannot prepare " + NAMESPACE + " on " + key()
                        + " (is the database running? see databases/docker-compose.yml)", e);
            }
            PREPARED.add(this);
        }
    }

    private static String oracleUrl() {
        return "jdbc:oracle:thin:@//" + env("ORACLE_HOST", "localhost") + ":" + env("ORACLE_PORT", "1521") + "/"
                + env("ORACLE_SERVICE", "FREEPDB1");
    }

    private static String sqlServerUrl() {
        return "jdbc:sqlserver://" + env("MSSQL_HOST", "localhost") + ":" + env("MSSQL_PORT", "1433")
                + ";encrypt=true;trustServerCertificate=true";
    }

    private static void admin(String url, String user, String password, String... sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement()) {
            for (String each : sql) {
                statement.execute(each);
            }
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
