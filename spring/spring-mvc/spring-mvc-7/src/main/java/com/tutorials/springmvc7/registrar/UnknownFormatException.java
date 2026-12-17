package com.tutorials.springmvc7.registrar;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

/**
 * Unknown export format. Extends {@link ErrorResponseException}, so it already IS a problem
 * detail (status, title, detail) and Spring MVC renders it without any {@code @ExceptionHandler}.
 *
 * @author Animesh Kumar Dubey
 */
public class UnknownFormatException extends ErrorResponseException {

    /**
     * @param format    the requested format
     * @param available the formats that exist
     */
    public UnknownFormatException(String format, List<String> available) {
        super(HttpStatus.NOT_FOUND);
        getBody().setTitle("Unknown export format");
        getBody().setDetail("No exporter for '" + format + "'. Available: " + String.join(", ", available));
    }
}
