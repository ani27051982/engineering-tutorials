package com.tutorials.springboot3.jdbcclient;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Reporting queries written in plain SQL with {@link JdbcClient} (Framework 6.1, auto-configured by Boot 3.2+).
 *
 * <p>JPA is great for loading and saving aggregates; for read-only reports SQL is often clearer.
 * {@code JdbcClient} is the fluent face of {@code JdbcTemplate}/{@code NamedParameterJdbcTemplate}:
 * named or positional parameters, and {@code query(Record.class)} maps columns to record components
 * by name ({@code titles} column to {@code titles} component), so no RowMapper is needed.
 *
 * @author Animesh Kumar Dubey
 */
@Repository
public class CatalogReportRepository {

    private final JdbcClient jdbc;

    /**
     * @param jdbc auto-configured from the application's DataSource
     */
    public CatalogReportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Titles and copies per author, most copies first (ties by name). The cast is for SQL Server, whose
     * SUM of an INT column is an INT and fails above 2147483647; the other databases widen it themselves.
     *
     * @param minTitles only authors with at least this many titles
     * @return one row per author
     */
    public List<AuthorStats> byAuthor(int minTitles) {
        return jdbc.sql("""
                        select author, count(*) as titles, sum(cast(copies as decimal(19))) as copies
                        from books
                        group by author
                        having count(*) >= :minTitles
                        order by copies desc, author
                        """) // Java 15 text block: readable multi-line SQL
                .param("minTitles", minTitles)
                .query(AuthorStats.class)
                .list();
    }
}
