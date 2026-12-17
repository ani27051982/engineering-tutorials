package com.tutorials.springboot3.catalog;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code POST /api/books}, as a Java record.
 *
 * <p>Records are ideal DTOs: immutable, with {@code equals/hashCode/toString} for free. Jackson binds
 * them through the canonical constructor, and Bean Validation annotations on the components are
 * propagated to the generated fields and accessors, so {@code @Valid} works unchanged.
 *
 * @param isbn          ISBN-13, hyphens allowed
 * @param title         title
 * @param author        author
 * @param publishedYear year of publication
 * @param copies        copies owned
 * @author Animesh Kumar Dubey
 */
public record BookRequest(
        @NotBlank @Pattern(regexp = "[0-9\\- ]{13,17}", message = "must be an ISBN-13") String isbn,
        @NotBlank @Size(max = 200) String title,
        @NotBlank @Size(max = 100) String author,
        @Min(1450) @Max(2100) int publishedYear,
        @Min(0) int copies) {
}
