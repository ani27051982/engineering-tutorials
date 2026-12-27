package com.tutorials.hibernate6.model;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.util.Arrays;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * A JPA {@link AttributeConverter}: stores a set of keywords as one comma-separated column.
 *
 * <p>Converters are the portable way (JPA 2.1+, same code in Hibernate 5, 6 and 7) to map a Java
 * type the database has no column type for. The database only sees a VARCHAR, so you cannot
 * query "books with keyword X" efficiently; use a real table when you need that.
 *
 * @author Animesh Kumar Dubey
 */
@Converter
public class KeywordsConverter implements AttributeConverter<Set<String>, String> {

    /**
     * Sorted on the way in, so the stored text is the same whatever order the set had. A keyword with
     * a comma is refused: it would come back as two keywords.
     */
    @Override
    public String convertToDatabaseColumn(Set<String> keywords) {
        if (keywords == null || keywords.isEmpty()) {
            return null;
        }
        for (String keyword : keywords) {
            if (keyword.indexOf(',') >= 0) {
                throw new IllegalArgumentException("a keyword must not contain a comma: " + keyword);
            }
        }
        return String.join(",", new TreeSet<>(keywords));
    }

    @Override
    public Set<String> convertToEntityAttribute(String column) {
        SortedSet<String> keywords = new TreeSet<>();
        if (column != null && !column.isBlank()) {
            keywords.addAll(Arrays.stream(column.split(",")).map(String::trim).collect(Collectors.toList()));
        }
        return keywords;
    }
}
