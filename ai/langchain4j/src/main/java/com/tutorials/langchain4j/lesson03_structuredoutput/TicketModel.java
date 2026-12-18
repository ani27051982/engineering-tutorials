package com.tutorials.langchain4j.lesson03_structuredoutput;

import java.util.List;

import dev.langchain4j.model.output.structured.Description;

/**
 * Lesson 03: the types an AI service can return. Records, enums, lists and nested records all map to
 * a JSON schema; {@link Description} text ends up in that schema and is the model's only hint about
 * what a field means, so write it like documentation for a junior colleague.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class TicketModel {

    private TicketModel() {
    }

    /**
     * Enum constants are sent as the allowed values. Their descriptions reach the model only when the
     * enum is the method's return type AND the model gets text instructions; as a record field, or in
     * a JSON schema, they are dropped (pinned by a regression test).
     */
    public enum Category {
        @Description("problems with an existing order: late, missing, wrong item")
        ORDER,
        @Description("a bike or part that needs fixing")
        REPAIR,
        @Description("invoices, refunds, double charges")
        BILLING,
        OTHER
    }

    public enum Priority { LOW, MEDIUM, HIGH }

    /** Nested record. */
    public record Customer(String name, String email) {
    }

    /** List element record. */
    public record LineItem(String product, int quantity, double unitPrice) {
    }

    /** The root record: nested record, enums and a list of records. */
    @Description("A support ticket extracted from one customer email")
    public record Ticket(
            Customer customer,
            Category category,
            @Description("HIGH when the customer is blocked or mentions a deadline") Priority priority,
            List<LineItem> items,
            @Description("one sentence, at most 15 words") String summary) {
    }
}
