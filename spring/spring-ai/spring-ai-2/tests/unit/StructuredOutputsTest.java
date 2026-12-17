package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.model.ChatResponse;

import com.tutorials.springai2.fake.FakeChatModel;
import com.tutorials.springai2.structured.BookRecommendation;
import com.tutorials.springai2.structured.StructuredOutputs;

import support.TestModels;

/**
 * Unit tests of structured output: records, generic lists, lists of strings and maps.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StructuredOutputsTest {

    private final FakeChatModel model = TestModels.chatModel();

    private final StructuredOutputs outputs = new StructuredOutputs(TestModels.clientBuilder(model), model);

    @Test
    void entityMapsTheAnswerToARecord() {
        BookRecommendation rec = outputs.recommend("a fantasy book");
        assertThat(rec).isEqualTo(new BookRecommendation("The Hobbit", "J. R. R. Tolkien", 1937, "fantasy",
                "A fantasy classic from 1937."));
    }

    @Test
    void parameterizedTypeReferenceKeepsTheListElementType() {
        List<BookRecommendation> recs = outputs.recommendSeveral("some science fiction");
        assertThat(recs).extracting(BookRecommendation::title).containsExactly("Dune", "Foundation", "Neuromancer");
    }

    @Test
    void byHandConversionEqualsEntity() {
        // entity() is "append format + call + convert"; doing it manually gives the same object.
        assertThat(outputs.recommendByHand("a gothic book")).isEqualTo(outputs.recommend("a gothic book"));
    }

    @Test
    void responseEntityReturnsMetadataAndObject() {
        ResponseEntity<ChatResponse, BookRecommendation> both = outputs.recommendWithMetadata("a romance");
        assertThat(both.entity().title()).isEqualTo("Pride and Prejudice");
        assertThat(both.response().getMetadata().getModel()).isEqualTo("fake-keyword-model");
    }

    @Test
    void listAndMapConverters() {
        assertThat(outputs.titles("fantasy titles")).containsExactly("The Hobbit");
        assertThat(outputs.titlesToAuthors("science fiction books and their authors"))
                .containsEntry("Dune", "Frank Herbert")
                .hasSize(3);
    }

    @Test
    void schemaDescribesEveryRecordComponent() {
        assertThat(outputs.schema()).contains("\"title\"", "\"author\"", "\"year\"", "\"genre\"", "\"reason\"",
                "Year of first publication");
    }
}
