package unit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.core.io.ClassPathResource;

import com.tutorials.springai2.chatclient.ChatClientBasics;
import com.tutorials.springai2.fake.FakeChatModel;
import com.tutorials.springai2.prompt.PromptTemplates;

import support.TestModels;

/**
 * Unit tests of the ChatClient fluent API and of prompt templates, without a Spring context.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ChatClientAndPromptTest {

    private final FakeChatModel model = TestModels.chatModel();

    private final ChatClientBasics basics = new ChatClientBasics(TestModels.clientBuilder(model));

    private final PromptTemplates templates = new PromptTemplates(model, TestModels.clientBuilder(model),
            new ClassPathResource("prompts/recommend.st"));

    @Test
    void plainCallReturnsText() {
        assertThat(basics.ask("hello")).startsWith("Hello! I am the library assistant.");
    }

    @Test
    void defaultSystemTextWithParameterReachesTheModel() {
        // defaultSystem("You are a {tone} librarian...") + param tone=friendly.
        assertThat(basics.askLibrarian("hello")).startsWith("[friendly librarian] Hello!");
    }

    @Test
    void perRequestSystemTextSetsThePersona() {
        assertThat(basics.askAs("strict archivist", "Recommend a mystery book"))
                .isEqualTo("[strict archivist] I recommend The Name of the Rose by Umberto Eco (1980).");
    }

    @Test
    void chatResponseExposesMetadata() {
        ChatResponse response = basics.askForResponse("hello");
        assertThat(response.getMetadata().getModel()).isEqualTo("fake-keyword-model");
        assertThat(response.getMetadata().getUsage().getTotalTokens()).isEqualTo(15);
    }

    @Test
    void finishReasonIsMappedToAPortableCategory() {
        // 2.1: the fake reports OpenAI-style "STOP"; FinishReasonCategory turns it into COMPLETED.
        assertThat(basics.finishReasonOf("hello")).isEqualTo(FinishReasonCategory.COMPLETED);
        assertThat(FinishReasonCategory.categorize("max_tokens")).isEqualTo(FinishReasonCategory.TRUNCATED);
    }

    @Test
    void explicitHistoryIsUsedByTheModel() {
        String answer = basics.askWithHistory(ChatClientBasics.history("My name is Grace", "Nice to meet you, Grace!"),
                "What is my name?");
        assertThat(answer).isEqualTo("Your name is Grace.");
    }

    @Test
    void streamingDeliversSeveralChunks() {
        assertThat(basics.stream("hello").collectList().block()).hasSizeGreaterThan(5)
                .first().isEqualTo("Hello! ");
    }

    @Test
    void promptObjectCanBePassedToTheClient() {
        assertThat(basics.askWithPrompt("Recommend a gothic book")).isEqualTo("[helpful assistant] I recommend Frankenstein by Mary Shelley (1818).");
    }

    @Test
    void templateFileRendersWithVariables() {
        assertThat(templates.render("fantasy", "Dune"))
                .isEqualTo("Recommend a fantasy book for a reader who liked Dune.\nAnswer with one title only.\n");
    }

    @Test
    void templatesWorkWithModelAndClientAlike() {
        // The reader liked Dune, so the model recommends the next science fiction book.
        assertThat(templates.recommendWithModel("science fiction", "Dune"))
                .isEqualTo("[concise librarian] I recommend Foundation by Isaac Asimov (1951).");
        assertThat(templates.recommendWithClient("science fiction", "Dune"))
                .isEqualTo("I recommend Foundation by Isaac Asimov (1951).");
    }

    @Test
    void customDelimitersLeaveJsonBracesAlone() {
        assertThat(templates.renderWithAngleBrackets("mystery"))
                .isEqualTo("Recommend a mystery book. Reply like {\"title\": \"...\"}.");
    }
}
