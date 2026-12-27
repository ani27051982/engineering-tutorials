package com.tutorials.mcp.lesson05_security;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Lesson 05: argument validation inside tool handlers.
 *
 * <p>The SDK already validates arguments against each tool's input schema (on by default,
 * {@code validateToolInputs(true)}). Validate again in the handler anyway:
 * <ul>
 *   <li>the schema is a contract for <b>shape</b>; business rules (this id exists, this member may act)
 *       belong in code;</li>
 *   <li>the schema check can be switched off, or a schema can be edited to something looser;</li>
 *   <li>tool arguments are written by a model that may be steered by injected text: treat them like
 *       any other untrusted input (strip control and invisible characters, bound lengths, allow-list
 *       formats, never build SQL, paths or shell commands by concatenation).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class InputGuard {

    /** A rejected argument; the message is safe to return to the model. */
    public static final class InvalidArgumentException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * Creates the exception.
         *
         * @param message what was wrong (never echo the raw value back)
         */
        public InvalidArgumentException(String message) {
            super(message);
        }
    }

    /**
     * C0/C1 control characters, zero-width characters, bidi overrides and isolates, and the Unicode "tag"
     * block: invisible to a human reviewer, visible to a model.
     */
    private static final Pattern INVISIBLE = Pattern.compile(
            "[\\p{Cc}\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]|[\\x{E0000}-\\x{E007F}]");

    private InputGuard() {
    }

    /**
     * A required free-text argument, cleaned and bounded.
     *
     * @param args      tool arguments
     * @param name      argument name
     * @param maxLength maximum length after cleaning
     * @return the cleaned value
     * @throws InvalidArgumentException if missing, not a string, empty or too long
     */
    public static String text(Map<String, Object> args, String name, int maxLength) {
        if (!(args.get(name) instanceof String raw)) {
            throw new InvalidArgumentException(name + " must be a string");
        }
        // Whitespace first: newline and tab are control characters too, and deleting them would glue
        // two words together.
        String cleaned = INVISIBLE.matcher(raw.replaceAll("\\s+", " ")).replaceAll("").replaceAll(" +", " ").trim();
        if (cleaned.isEmpty()) {
            throw new InvalidArgumentException(name + " must not be empty");
        }
        if (cleaned.length() > maxLength) {
            throw new InvalidArgumentException(name + " must be at most " + maxLength + " characters");
        }
        return cleaned;
    }

    /**
     * A required argument that must match an allow-list pattern exactly.
     *
     * @param args    tool arguments
     * @param name    argument name
     * @param pattern the full-match pattern
     * @return the value
     * @throws InvalidArgumentException if missing or not matching
     */
    public static String matching(Map<String, Object> args, String name, Pattern pattern) {
        if (!(args.get(name) instanceof String raw) || !pattern.matcher(raw).matches()) {
            throw new InvalidArgumentException(name + " has an invalid format");
        }
        return raw;
    }

    /**
     * Whether a string carries invisible characters (also used by the poisoning scanner).
     *
     * @param value any text
     * @return {@code true} if it does
     */
    public static boolean hasInvisibleCharacters(String value) {
        return value != null && INVISIBLE.matcher(value.replace("\n", "").replace("\r", "").replace("\t", ""))
                .find();
    }
}
