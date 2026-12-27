package com.tutorials.springboot4.versioning;

import java.util.List;

import com.tutorials.springboot4.catalog.Genre;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.jspecify.annotations.Nullable;

/**
 * Body of {@code POST /api/books} (version 2.0). Bean Validation (Hibernate Validator 9,
 * Jakarta Validation 3.1) checks the shape; the service checks the business rules.
 *
 * <p>Components are {@code @Nullable} because a client may omit them: it is the validation
 * annotations that turn "absent" into a 400, before the controller method runs.
 *
 * @param isbn     13 digits
 * @param title    title
 * @param subtitle optional subtitle
 * @param authors  author names
 * @param year     publication year
 * @param genre    shelf
 * @author Animesh Kumar Dubey
 */
public record NewBookRequest(
        @NotNull @Pattern(regexp = "\\d{13}", message = "must be 13 digits") @Nullable String isbn,
        @NotBlank @Size(max = 255) @Nullable String title,
        @Size(max = 255) @Nullable String subtitle,
        @NotEmpty @Nullable List<@NotBlank @Pattern(regexp = NOT_THE_SEPARATOR, message = "must be one name") String> authors,
        int year,
        @NotNull @Nullable Genre genre) {

    /** The names are stored joined with " &amp; ", so a lone {@code &} would split one author in two; "AT&amp;T" is fine. */
    private static final String NOT_THE_SEPARATOR = "(?s)(?!.*(^|\\s)&(\\s|$)).*";
}
