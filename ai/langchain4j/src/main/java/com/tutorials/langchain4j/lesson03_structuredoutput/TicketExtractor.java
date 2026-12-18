package com.tutorials.langchain4j.lesson03_structuredoutput;

import java.util.List;

import com.tutorials.langchain4j.lesson03_structuredoutput.TicketModel.Category;
import com.tutorials.langchain4j.lesson03_structuredoutput.TicketModel.LineItem;
import com.tutorials.langchain4j.lesson03_structuredoutput.TicketModel.Ticket;

import dev.langchain4j.service.Result;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

/**
 * Lesson 03: the return type is the contract. AiServices picks the output strategy from it:
 * <ul>
 *   <li>POJO / record (and List of records): a JSON schema, sent as {@code ResponseFormat} when the
 *       model declares {@code RESPONSE_FORMAT_JSON_SCHEMA}, otherwise as text instructions.</li>
 *   <li>enum, boolean, numbers, dates: text instructions ("answer strictly with one of these enums").</li>
 *   <li>{@code List<String>}: one item per line (or {"values": [...]} with JSON schema).</li>
 * </ul>
 *
 * <p>Author: Animesh Kumar Dubey
 */
@SystemMessage("You extract structured data from customer emails of a bicycle shop.")
public interface TicketExtractor {

    @UserMessage("Extract a support ticket from this email: {{it}}")
    Ticket extract(String email);

    @UserMessage("Classify this email: {{it}}")
    Category classify(String email);

    @UserMessage("Is this email urgent? {{it}}")
    boolean urgent(String email);

    @UserMessage("List the products mentioned in this email: {{it}}")
    List<String> products(String email);

    @UserMessage("Extract the line items of this email: {{it}}")
    List<LineItem> lineItems(String email);

    /** Result works with structured types too: typed content plus metadata. */
    @UserMessage("Extract a support ticket from this email: {{it}}")
    Result<Ticket> extractWithMetadata(String email);
}
