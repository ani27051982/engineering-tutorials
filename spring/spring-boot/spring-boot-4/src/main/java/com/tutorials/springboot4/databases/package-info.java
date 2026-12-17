/**
 * The book table on real databases: the same {@code books} rows through Spring Data JPA
 * (Hibernate 7), {@code JdbcClient} and {@code JdbcTemplate}, plus a runnable demo. The database is
 * chosen by a Spring profile (postgresql, mysql, oracle, sqlserver); without one it is H2.
 *
 * <p>{@code @NullMarked}: every type in this package is non-null unless annotated
 * {@code @Nullable} (JSpecify). Spring Boot 4 and Spring Framework 7 are annotated the same way.
 *
 * @author Animesh Kumar Dubey
 */
@NullMarked
package com.tutorials.springboot4.databases;

import org.jspecify.annotations.NullMarked;
