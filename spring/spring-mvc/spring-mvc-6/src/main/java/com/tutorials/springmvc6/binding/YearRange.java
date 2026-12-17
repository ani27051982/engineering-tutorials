package com.tutorials.springmvc6.binding;

/**
 * An optional range of publication years, bound from {@code years.from} / {@code years.to}.
 *
 * @param from lower bound, inclusive, may be {@code null}
 * @param to   upper bound, inclusive, may be {@code null}
 * @author Animesh Kumar Dubey
 */
public record YearRange(Integer from, Integer to) {
}
