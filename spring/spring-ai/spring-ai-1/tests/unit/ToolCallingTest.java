package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.model.tool.ToolCallingManager;

import com.tutorials.springai1.fake.FakeChatModel;
import com.tutorials.springai1.tools.LateFeeCalculator;
import com.tutorials.springai1.tools.LibraryTools;
import com.tutorials.springai1.tools.ToolCallingService;

import support.TestModels;

/**
 * Unit tests of the tools themselves (plain Java) and of the tool-calling round trip.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ToolCallingTest {

    private final LibraryTools tools = new LibraryTools(TestModels.catalog());

    private final FakeChatModel model = TestModels.chatModel();

    private final ToolCallingService service = new ToolCallingService(TestModels.clientBuilder(model), model, tools,
            ToolCallingManager.builder().build());

    @Test
    void toolsArePlainMethodsAndCanBeTestedDirectly() {
        assertThat(tools.checkAvailability("foundation")).isEqualTo("Foundation: 0 of 3 copies available");
        assertThat(tools.checkAvailability("Ulysses")).isEqualTo("No book titled 'Ulysses' in the catalogue");
        assertThat(tools.findBooksByAuthor("Asimov")).containsExactly("Foundation by Isaac Asimov (1951)");
        assertThat(tools.reserveBook("Dune", new ToolContext(Map.of(LibraryTools.MEMBER_ID, "M-7"))))
                .isEqualTo("Reserved Dune for member M-7 (reservation R-M-7-dune)");
        assertThat(tools.reserveBook("Dune", new ToolContext(Map.of()))).isEqualTo("Please sign in to reserve books.");
    }

    @Test
    void lateFeeIsCapped() {
        LateFeeCalculator calc = new LateFeeCalculator();
        assertThat(calc.apply(new LateFeeCalculator.Request(6)))
                .isEqualTo(new LateFeeCalculator.Fee(6, new BigDecimal("1.50"), false));
        assertThat(calc.apply(new LateFeeCalculator.Request(100)))
                .isEqualTo(new LateFeeCalculator.Fee(100, new BigDecimal("10.00"), true));
        assertThat(calc.apply(new LateFeeCalculator.Request(-3)).euros()).isEqualByComparingTo("0");
    }

    @Test
    void modelUsesAnnotatedToolAndSummarisesTheResult() {
        assertThat(service.ask("Is Dune available?", "M-1"))
                .isEqualTo("Here is what the library system says: Dune: 3 of 4 copies available");
        assertThat(service.ask("Which books by Tolkien do you have?", "M-1"))
                .isEqualTo("Here is what the library system says: The Hobbit by J. R. R. Tolkien (1937)");
    }

    @Test
    void functionToolCallbackReturnsJson() {
        assertThat(service.ask("What is the late fee for 8 days late?", "M-1"))
                .isEqualTo("Here is what the library system says: {\"daysLate\":8,\"euros\":2.00,\"capped\":false}");
    }

    @Test
    void returnDirectToolAnswersWithoutASecondModelTurn() {
        assertThat(service.ask("Please reserve The Hobbit", "M-42"))
                .isEqualTo("Reserved The Hobbit for member M-42 (reservation R-M-42-the-hobbit)");
        assertThat(model.callCount()).isEqualTo(1);
    }

    @Test
    void withoutToolsTheModelCannotLookThingsUp() {
        assertThat(service.askWithoutTools("Is Dune available?")).startsWith("I can help with books");
    }

    @Test
    void toolDefinitionsComeFromAnnotationsAndFunctions() {
        assertThat(service.toolNames()).containsExactlyInAnyOrder("checkAvailability", "findBooksByAuthor",
                "reserveBook", "lateFee");
        // ToolContext parameters are not part of the schema: the model never sees them.
        assertThat(service.inputSchema("reserveBook")).contains("\"title\"").doesNotContain("toolContext");
        assertThat(service.inputSchema("lateFee")).contains("\"daysLate\"");
    }

    @Test
    void userControlledLoopExposesEveryStep() {
        ToolCallingService.LoopTrace trace = service.userControlledLoop("How many copies of Neuromancer?");
        assertThat(trace.steps()).containsExactly(
                "model asked for checkAvailability {\"title\":\"Neuromancer\"}",
                "tools answered, conversation has 3 messages");
        assertThat(trace.answer()).isEqualTo("Here is what the library system says: Neuromancer: 2 of 2 copies available");
    }
}
