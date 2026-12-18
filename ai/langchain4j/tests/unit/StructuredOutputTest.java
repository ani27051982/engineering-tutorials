package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.lesson03_structuredoutput.SchemaPrinter;
import com.tutorials.langchain4j.lesson03_structuredoutput.StructuredOutputs;
import com.tutorials.langchain4j.lesson03_structuredoutput.TicketExtractor;
import com.tutorials.langchain4j.lesson03_structuredoutput.TicketModel.Category;
import com.tutorials.langchain4j.lesson03_structuredoutput.TicketModel.LineItem;
import com.tutorials.langchain4j.lesson03_structuredoutput.TicketModel.Priority;
import com.tutorials.langchain4j.lesson03_structuredoutput.TicketModel.Ticket;

import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.service.Result;

/**
 * Lesson 03 (03-structured-output): typed return values, JSON schema versus text instructions.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("unit")
class StructuredOutputTest {

    private final FakeChatModel schemaModel = StructuredOutputs.model(true);
    private final TicketExtractor extractor = StructuredOutputs.extractor(schemaModel);

    @Test
    void extractsANestedRecord() {
        Ticket ticket = extractor.extract(StructuredOutputs.EMAIL);
        assertThat(ticket.customer().name()).isEqualTo("Ana Lima");
        assertThat(ticket.category()).isEqualTo(Category.ORDER);
        assertThat(ticket.priority()).isEqualTo(Priority.HIGH);
        assertThat(ticket.items()).containsExactly(
                new LineItem("Aero Helmet", 1, 89.90), new LineItem("Bottle Cage", 2, 12.50));
    }

    @Test
    void schemaCapableModelGetsAJsonSchemaResponseFormat() {
        extractor.extract(StructuredOutputs.EMAIL);
        var format = schemaModel.lastRequest().responseFormat();
        assertThat(format.type()).isEqualTo(ResponseFormatType.JSON);
        assertThat(format.jsonSchema().name()).isEqualTo("Ticket");
    }

    @Test
    void enumsBooleansAndListsAreParsed() {
        assertThat(extractor.classify(StructuredOutputs.EMAIL)).isEqualTo(Category.ORDER);
        assertThat(extractor.urgent(StructuredOutputs.EMAIL)).isTrue();
        assertThat(extractor.products(StructuredOutputs.EMAIL)).containsExactly("Aero Helmet", "Bottle Cage");
        assertThat(extractor.lineItems(StructuredOutputs.EMAIL)).hasSize(2);
    }

    @Test
    void resultWrapsTypedContent() {
        Result<Ticket> result = extractor.extractWithMetadata(StructuredOutputs.EMAIL);
        assertThat(result.content().customer().email()).contains("@");
        assertThat(result.tokenUsage()).isNotNull();
    }

    @Test
    void withoutSchemaSupportFormatInstructionsAreAppendedToTheUserMessage() {
        FakeChatModel textModel = StructuredOutputs.model(false);
        Ticket ticket = StructuredOutputs.extractor(textModel).extract(StructuredOutputs.EMAIL);
        assertThat(ticket.customer().name()).isEqualTo("Ana Lima");
        assertThat(textModel.lastRequest().responseFormat()).isNull();
        assertThat(Requests.lastUserText(textModel.lastRequest()))
                .contains("You must answer strictly in the following JSON format");
    }

    @Test
    void withoutSchemaSupportAListOfRecordsFails() {
        TicketExtractor textExtractor = StructuredOutputs.extractor(StructuredOutputs.model(false));
        assertThatThrownBy(() -> textExtractor.lineItems(StructuredOutputs.EMAIL))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void schemaDescribesFieldsWithTheirDescriptions() {
        Map<String, Object> schema = SchemaPrinter.toMap(SchemaPrinter.schemaOfMethod(TicketExtractor.class, "extract")
                .orElseThrow());
        Map<String, Object> root = (Map<String, Object>) schema.get("schema");
        Map<String, Object> properties = (Map<String, Object>) root.get("properties");
        assertThat(properties).containsOnlyKeys("customer", "category", "priority", "items", "summary");
        assertThat((Map<String, Object>) properties.get("summary")).containsEntry("description", "one sentence, at most 15 words");
        assertThat((List<String>) ((Map<String, Object>) properties.get("category")).get("enum"))
                .containsExactly("ORDER", "REPAIR", "BILLING", "OTHER");
    }
}
