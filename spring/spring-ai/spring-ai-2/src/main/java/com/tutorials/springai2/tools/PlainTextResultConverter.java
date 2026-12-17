package com.tutorials.springai2.tools;

import java.lang.reflect.Type;

import org.springframework.ai.tool.execution.ToolCallResultConverter;

/**
 * Converts a tool's return value to plain text instead of JSON.
 *
 * <p>By default Spring AI serialises every tool result to JSON, so a {@code String} result becomes
 * {@code "\"Reserved ...\""} with quotes. That is fine when the model reads it, but a
 * {@code returnDirect} tool sends its result straight to the user, who should not see JSON quotes.
 * Pick this converter with {@code @Tool(resultConverter = PlainTextResultConverter.class)}.
 *
 * @author Animesh Kumar Dubey
 */
public class PlainTextResultConverter implements ToolCallResultConverter {

    /**
     * Returns {@code String.valueOf(result)}; void methods become "Done".
     *
     * @param result     the value the tool method returned (may be null)
     * @param returnType the declared return type of the tool method
     * @return the result as plain text
     */
    @Override
    public String convert(Object result, Type returnType) {
        if (returnType == Void.TYPE) {
            return "Done";
        }
        return String.valueOf(result);
    }
}
