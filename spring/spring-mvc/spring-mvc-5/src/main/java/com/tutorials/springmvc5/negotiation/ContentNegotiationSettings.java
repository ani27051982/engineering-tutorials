package com.tutorials.springmvc5.negotiation;

import org.springframework.http.MediaType;
import org.springframework.web.servlet.config.annotation.ContentNegotiationConfigurer;

/**
 * How the API decides between JSON and CSV.
 *
 * <p>Two strategies, checked in order:
 * <ol>
 *   <li>a {@code ?format=csv} / {@code ?format=json} query parameter (handy in a browser);</li>
 *   <li>the standard {@code Accept} header ({@code Accept: text/csv}).</li>
 * </ol>
 * With neither (or {@code Accept: *}{@code /*}) the default is JSON.
 *
 * <p>Spring 5.2.4/5.3 turned OFF the old "path extension" strategy ({@code /books.csv}) by
 * default because it caused security problems (reflected file download) and ambiguity; Spring 6
 * removed suffix matching from request mappings and Spring 7 deleted the API entirely. A query
 * parameter is the recommended replacement.
 *
 * @author Animesh Kumar Dubey
 */
public final class ContentNegotiationSettings {

    /** Name of the query parameter that picks the format. */
    public static final String FORMAT_PARAMETER = "format";

    private ContentNegotiationSettings() {
    }

    /**
     * Applies the settings; called from {@code WebConfig.configureContentNegotiation}.
     *
     * @param configurer Spring MVC's content negotiation builder
     */
    public static void apply(ContentNegotiationConfigurer configurer) {
        configurer
                .favorParameter(true)                 // enable ?format=...
                .parameterName(FORMAT_PARAMETER)
                .mediaType("json", MediaType.APPLICATION_JSON)
                .mediaType("csv", BookCsvHttpMessageConverter.TEXT_CSV)
                .defaultContentType(MediaType.APPLICATION_JSON); // when the client does not say
    }
}
