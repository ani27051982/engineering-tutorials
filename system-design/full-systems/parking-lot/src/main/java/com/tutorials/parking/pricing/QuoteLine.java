package com.tutorials.parking.pricing;

/**
 * One line of a receipt.
 *
 * @param rule        the rule that wrote it
 * @param text        what it means
 * @param amountMinor its effect on the total (negative for a discount)
 * @author Animesh Kumar Dubey
 */
public record QuoteLine(String rule, String text, long amountMinor) {
}
