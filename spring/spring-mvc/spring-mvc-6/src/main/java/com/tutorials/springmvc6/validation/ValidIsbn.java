package com.tutorials.springmvc6.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Custom Bean Validation constraint: the annotated string must be a valid ISBN-13.
 *
 * <p>Built-in constraints ({@code @NotBlank}, {@code @Size}, ...) cover simple shapes; anything
 * with real logic (here: a checksum) becomes a custom constraint = an annotation plus a
 * {@link jakarta.validation.ConstraintValidator}. Spring MVC runs it automatically for every
 * {@code @Valid @RequestBody}, exactly like the built-in ones, and (since Spring 6.1) also for a
 * constrained {@code @PathVariable} or {@code @RequestParam}.
 *
 * <p>Only the import changed compared with spring-mvc-5: {@code javax.validation} became
 * {@code jakarta.validation} (Jakarta EE 9+ namespace, required by Spring 6).
 *
 * @author Animesh Kumar Dubey
 */
@Documented
@Constraint(validatedBy = IsbnValidator.class) // the class that holds the actual check
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME) // must be visible at runtime for the validator to find it
public @interface ValidIsbn {

    /** @return the error message; the three attributes below are required by the spec */
    String message() default "must be a valid ISBN-13";

    /** @return validation groups (unused here, but mandatory) */
    Class<?>[] groups() default {};

    /** @return payload for clients of the API (unused here, but mandatory) */
    Class<? extends Payload>[] payload() default {};
}
