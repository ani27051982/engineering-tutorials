package com.tutorials.springmvc7.httpservice;

import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Declarative client for the operations endpoints. It lives in a different HTTP service
 * <em>group</em> ("ops") from {@link CatalogClient} ("catalog"), so each group can get its own
 * client configuration (here: only the catalog group sends an API version header).
 *
 * @author Animesh Kumar Dubey
 */
@HttpExchange("/api/ops")
public interface OpsClient {

    /**
     * @return catalogue statistics
     */
    @GetExchange("/stats")
    StatsController.CatalogStats stats();
}
