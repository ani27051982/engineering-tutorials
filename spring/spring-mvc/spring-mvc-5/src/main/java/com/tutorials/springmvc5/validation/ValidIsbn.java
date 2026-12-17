package com.tutorials.springmvc5.validation;

import javax.validation.Constraint;
import javax.validation.Payload;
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
 * {@link javax.validation.ConstraintValidator}. Spring MVC runs it automatically for every
 * {@code @Valid @RequestBody}, exactly like the built-in ones.
 *
 * @author Animesh Kumar Dubey
 */
@Documented
@Constraint(validatedBy = IsbnValidator.class) // the class that holds the actual check
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME) // must be visible at runtime for the validator to find it
public @interface ValidIsbn {

    /** @return the error message; the three attributes below are required by the spec */
    String message() default "must be a valid ISBN-13";

    /** @return validation groups (unused here, but mandatory) */
    Class<?>[] groups() default {};

    /** @return payload for clients of the API (unused here, but mandatory) */
    Class<? extends Payload>[] payload() default {};
}
