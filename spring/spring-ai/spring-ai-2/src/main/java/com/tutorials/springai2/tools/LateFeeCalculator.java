package com.tutorials.springai2.tools;

import java.math.BigDecimal;
import java.util.function.Function;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;

/**
 * A tool written as a {@link Function} instead of an annotated method.
 *
 * <p>{@link FunctionToolCallback} wraps any {@code Function<I, O>}: the input type {@code I}
 * (a record here) defines the JSON schema of the arguments, the output is serialised to JSON.
 * This style suits tools that are created dynamically or come from code you cannot annotate.
 *
 * @author Animesh Kumar Dubey
 */
public class LateFeeCalculator implements Function<LateFeeCalculator.Request, LateFeeCalculator.Fee> {

    /** Fee per day and book, as in the library policy text used for RAG. */
    public static final BigDecimal PER_DAY = new BigDecimal("0.25");

    /** The fee never exceeds this amount per book. */
    public static final BigDecimal CAP = new BigDecimal("10.00");

    /**
     * Tool input.
     *
     * @param daysLate number of days the book is overdue
     */
    public record Request(int daysLate) {
    }

    /**
     * Tool output.
     *
     * @param daysLate days overdue, echoed back
     * @param euros    fee in euros
     * @param capped   whether the cap applied
     */
    public record Fee(int daysLate, BigDecimal euros, boolean capped) {
    }

    /**
     * Computes the late fee: 0.25 euros per day, capped at 10 euros.
     *
     * @param request days overdue; negative values count as 0
     * @return the fee
     */
    @Override
    public Fee apply(Request request) {
        int days = Math.max(0, request.daysLate());
        BigDecimal raw = PER_DAY.multiply(BigDecimal.valueOf(days));
        boolean capped = raw.compareTo(CAP) > 0;
        return new Fee(days, (capped ? CAP : raw).setScale(2), capped);
    }

    /**
     * Wraps this function as a tool named {@code lateFee}.
     *
     * @return the tool callback
     */
    public static ToolCallback toolCallback() {
        return FunctionToolCallback.builder("lateFee", new LateFeeCalculator())
                .description("Calculate the late fee in euros for a book returned some days late")
                .inputType(Request.class)
                .build();
    }
}
