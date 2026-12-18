package com.tutorials.langchain4j.support;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import javax.sql.DataSource;

import org.postgresql.ds.PGSimpleDataSource;

/**
 * Parses a libpq-style URL such as {@code postgresql://user:password@host:5432/db} (the format of
 * the {@code PGVECTOR_URL} environment variable) into the parts LangChain4j's PgVector builder
 * wants. The JDBC driver itself only accepts {@code jdbc:postgresql://host:port/db}, so the URL
 * cannot be handed to it as is.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public record PostgresUrl(String host, int port, String database, String user, String password) {

    /** Environment variable the integration tests read. */
    public static final String ENV = "PGVECTOR_URL";

    /**
     * @param url {@code postgresql://} or {@code postgres://} URL; password and port are optional
     */
    public static PostgresUrl parse(String url) {
        URI uri = URI.create(url.trim());
        if (!"postgresql".equals(uri.getScheme()) && !"postgres".equals(uri.getScheme())) {
            throw new IllegalArgumentException("not a postgresql:// URL: " + url);
        }
        String user = "postgres";
        String password = "";
        String userInfo = uri.getRawUserInfo();
        if (userInfo != null) {
            int colon = userInfo.indexOf(':');
            user = decode(colon < 0 ? userInfo : userInfo.substring(0, colon));
            password = colon < 0 ? "" : decode(userInfo.substring(colon + 1));
        }
        String path = uri.getPath() == null ? "" : uri.getPath().replaceFirst("^/", "");
        return new PostgresUrl(
                uri.getHost(),
                uri.getPort() < 0 ? 5432 : uri.getPort(),
                path.isEmpty() ? user : path,  // libpq default: database named like the user
                user,
                password);
    }

    /** The JDBC form, without credentials. */
    public String jdbcUrl() {
        return "jdbc:postgresql://" + host + ":" + port + "/" + database;
    }

    /** A pooled-free DataSource; fine for lessons and tests, use HikariCP in production. */
    public DataSource dataSource() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerNames(new String[] {host});
        ds.setPortNumbers(new int[] {port});
        ds.setDatabaseName(database);
        ds.setUser(user);
        if (!password.isEmpty()) {
            ds.setPassword(password);
        }
        return ds;
    }

    /** Password masked, safe to log. */
    @Override
    public String toString() {
        return "PostgresUrl[" + user + "@" + host + ":" + port + "/" + database
                + (password.isEmpty() ? "" : ", password=***") + "]";
    }

    /** Percent-decoding only: URLDecoder alone would turn a '+' in a password into a space. */
    private static String decode(String s) {
        return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8);
    }
}
