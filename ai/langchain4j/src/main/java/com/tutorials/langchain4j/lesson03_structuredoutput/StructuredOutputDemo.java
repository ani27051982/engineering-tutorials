package com.tutorials.langchain4j.lesson03_structuredoutput;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.lesson03_structuredoutput.TicketModel.Ticket;

/**
 * Lesson 03 entry point.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class StructuredOutputDemo {

    private StructuredOutputDemo() {
    }

    public static void main(String[] args) {
        System.out.println("== 03-structured-output ==");
        FakeChatModel schemaModel = StructuredOutputs.model(true);
        TicketExtractor extractor = StructuredOutputs.extractor(schemaModel);

        Ticket ticket = extractor.extract(StructuredOutputs.EMAIL);
        System.out.println("record:        " + ticket.customer().name() + " / " + ticket.category() + " / "
                + ticket.priority() + " / " + ticket.items().size() + " items");
        System.out.println("response fmt:  " + schemaModel.lastRequest().responseFormat().type()
                + " schema=" + schemaModel.lastRequest().responseFormat().jsonSchema().name());
        System.out.println("enum:          " + extractor.classify(StructuredOutputs.EMAIL));
        System.out.println("boolean:       " + extractor.urgent(StructuredOutputs.EMAIL));
        System.out.println("List<String>:  " + extractor.products(StructuredOutputs.EMAIL));
        System.out.println("List<record>:  " + extractor.lineItems(StructuredOutputs.EMAIL));

        FakeChatModel textModel = StructuredOutputs.model(false);
        StructuredOutputs.extractor(textModel).extract(StructuredOutputs.EMAIL);
        String user = Requests.lastUserText(textModel.lastRequest());
        System.out.println("no schema cap: instructions appended -> "
                + user.substring(user.indexOf("You must")).lines().findFirst().orElse(""));
        try {
            StructuredOutputs.extractor(textModel).lineItems(StructuredOutputs.EMAIL);
        } catch (IllegalStateException e) {
            System.out.println("no schema cap: List<record> fails with " + e.getClass().getSimpleName());
        }
    }
}
