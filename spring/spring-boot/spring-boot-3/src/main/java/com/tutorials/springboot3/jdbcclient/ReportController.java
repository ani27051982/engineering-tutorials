package com.tutorials.springboot3.jdbcclient;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/reports/authors?minTitles=1}: the JdbcClient report over HTTP.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class ReportController {

    private final CatalogReportRepository reports;

    /**
     * @param reports the SQL report repository
     */
    public ReportController(CatalogReportRepository reports) {
        this.reports = reports;
    }

    /**
     * @param minTitles minimum number of titles per author (default 1)
     * @return per-author statistics
     */
    @GetMapping("/api/reports/authors")
    public List<AuthorStats> authors(@RequestParam(defaultValue = "1") int minTitles) {
        return reports.byAuthor(minTitles);
    }
}
