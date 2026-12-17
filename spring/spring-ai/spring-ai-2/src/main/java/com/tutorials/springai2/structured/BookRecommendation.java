package com.tutorials.springai2.structured;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * The target type of structured output: the model must answer with JSON matching this record.
 *
 * <p>{@code BeanOutputConverter} generates a JSON schema from the record (property names, types,
 * descriptions) and appends it to the prompt. {@link JsonPropertyDescription} texts end up in the
 * schema and act as instructions for each field; {@link JsonPropertyOrder} keeps the schema, and
 * therefore the prompt, stable.
 *
 * @param title  book title
 * @param author author name
 * @param year   year of first publication
 * @param genre  genre of the book
 * @param reason one sentence explaining the choice
 * @author Animesh Kumar Dubey
 */
@JsonPropertyOrder({"title", "author", "year", "genre", "reason"})
public record BookRecommendation(
        @JsonPropertyDescription("Title exactly as in the catalogue") String title,
        @JsonPropertyDescription("Author full name") String author,
        @JsonPropertyDescription("Year of first publication") int year,
        @JsonPropertyDescription("Genre in lower case") String genre,
        @JsonPropertyDescription("One sentence explaining why this book fits") String reason) {
}
