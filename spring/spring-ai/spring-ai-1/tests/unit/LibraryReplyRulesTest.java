package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.transformer.KeywordMetadataEnricher;

import com.tutorials.springai1.fake.FakeChatModel;
import com.tutorials.springai1.structured.BookRecommendation;

import support.TestModels;

/**
 * Unit tests of the fake model's domain rules: each test sends the exact prompt Spring AI would
 * send (format instructions, evaluator templates, enricher templates) and checks the reply.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LibraryReplyRulesTest {

    private final FakeChatModel model = TestModels.chatModel();

    private String ask(String text) {
        return model.call(new Prompt(new UserMessage(text))).getResult().getOutput().getText();
    }

    @Test
    void answersWithJsonThatFollowsTheSchemaItWasGiven() {
        BeanOutputConverter<BookRecommendation> converter = new BeanOutputConverter<>(BookRecommendation.class);
        String json = ask("Recommend a fantasy book\n" + converter.getFormat());
        // The converter can parse what the model produced: that is the whole contract.
        BookRecommendation rec = converter.convert(json);
        assertThat(rec.title()).isEqualTo("The Hobbit");
        assertThat(rec.year()).isEqualTo(1937);
        assertThat(rec.reason()).isEqualTo("A fantasy classic from 1937.");
    }

    @Test
    void answersCommaSeparatedListsWhenAskedTo() {
        String reply = ask("List science fiction titles\nRespond with only a list of comma-separated values, "
                + "without any leading or trailing text.");
        assertThat(reply).isEqualTo("Dune, Foundation, Neuromancer");
    }

    @Test
    void extractsKeywordsLikeTheEnricherExpects() {
        Document doc = new Document("Late returns cost money. Late fees are capped. Fees apply per book.");
        List<Document> enriched = KeywordMetadataEnricher.builder(model).keywordCount(2).build().apply(List.of(doc));
        // "late" and "fee" each occur twice: highest frequency wins, first appearance breaks ties.
        assertThat(enriched.get(0).getMetadata()).containsEntry("excerpt_keywords", "late, fee");
    }

    @Test
    void answersFromTheContextSentenceWithMostSharedWords() {
        String reply = ask("""
                How long is the loan period?

                Context information is below, surrounded by ---------------------

                ---------------------
                Members can borrow up to five books. The standard loan period is 21 days.
                ---------------------
                """);
        assertThat(reply).isEqualTo("The standard loan period is 21 days.");
    }

    @Test
    void remembersOnlyWhatIsInThePrompt() {
        // Without earlier turns in the prompt the model cannot know the name: LLMs are stateless.
        assertThat(ask("What is my name?")).isEqualTo("I don't know your name yet.");
        String withHistory = model.call(new Prompt(List.of(new UserMessage("My name is Ada"),
                new UserMessage("What is my name?")))).getResult().getOutput().getText();
        assertThat(withHistory).isEqualTo("Your name is Ada.");
    }
}
