package com.tutorials.springmvc6.httpinterface;

import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.util.List;

/**
 * An HTTP interface: a Java interface that <em>describes</em> HTTP endpoints with
 * {@code @HttpExchange} annotations (Spring 6.0).
 *
 * <p>The same interface is used on both sides:
 * <ul>
 *   <li><b>client</b>: {@code HttpServiceProxyFactory} generates an implementation that sends
 *       the HTTP requests (see {@link HttpInterfaceClients});</li>
 *   <li><b>server</b>: since Spring 6.1 a controller can implement the interface and Spring MVC
 *       maps its methods from the {@code @HttpExchange} annotations (see
 *       {@link CatalogApiController}).</li>
 * </ul>
 * One contract, compiled on both ends: a renamed path or parameter breaks the build, not
 * production.
 *
 * @author Animesh Kumar Dubey
 */
@HttpExchange(url = "/api/catalog", accept = "application/json")
public interface CatalogApi {

    /**
     * {@code GET /api/catalog/summary}
     *
     * @return counts and year range
     */
    @GetExchange("/summary")
    CatalogSummary summary();

    /**
     * {@code GET /api/catalog/titles?author=..}
     *
     * @param author optional author filter
     * @return titles in alphabetical order
     */
    @GetExchange("/titles")
    List<String> titles(@RequestParam(required = false) String author);
}
