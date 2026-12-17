package unit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import com.tutorials.springai2.catalog.BookCatalog;
import com.tutorials.springai2.chatclient.ChatClientBasics;
import com.tutorials.springai2.embedding.SemanticSearch;
import com.tutorials.springai2.etl.IngestionPipeline;
import com.tutorials.springai2.fake.FakeChatModel;
import com.tutorials.springai2.memory.ConversationService;
import com.tutorials.springai2.rag.RagService;
import com.tutorials.springai2.structured.StructuredOutputs;
import com.tutorials.springai2.tools.LibraryTools;
import com.tutorials.springai2.tools.ToolCallingService;
import com.tutorials.springai2.web.ApiExceptionHandler;
import com.tutorials.springai2.web.AssistantController;

import support.TestModels;

/**
 * Unit test of the REST controller with standalone MockMvc: no Spring context, no server; the
 * controller is wired by hand to services over the fake models.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AssistantControllerTest {

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        FakeChatModel model = TestModels.chatModel();
        BookCatalog catalog = TestModels.catalog();
        SimpleVectorStore store = SimpleVectorStore.builder(TestModels.embeddingModel()).build();
        new IngestionPipeline(new ClassPathResource("docs/library-policies.txt"),
                new ClassPathResource("docs/books.json"), model).ingestInto(store);
        AssistantController controller = new AssistantController(
                new ChatClientBasics(TestModels.clientBuilder(model)),
                new ConversationService(TestModels.clientBuilder(model), TestModels.sessionService()),
                new StructuredOutputs(TestModels.clientBuilder(model), model),
                new ToolCallingService(TestModels.clientBuilder(model), model, new LibraryTools(catalog),
                        ToolCallingManager.builder().build()),
                new RagService(TestModels.clientBuilder(model), store),
                new SemanticSearch(TestModels.embeddingModel(), catalog));
        // Standalone setup needs the validator and the advice registered explicitly.
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ApiExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    void askReturnsTheLibrarianAnswer() throws Exception {
        mvc.perform(post("/api/assistant/ask").contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"hello\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.startsWith("[friendly librarian] Hello!")));
    }

    @Test
    void blankQuestionIsRejectedBeforeAnyModelCall() throws Exception {
        mvc.perform(post("/api/assistant/ask").contentType(MediaType.APPLICATION_JSON).content("{\"question\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.question").exists());
    }

    @Test
    void recommendReturnsTheStructuredRecord() throws Exception {
        mvc.perform(post("/api/assistant/recommend").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"a mystery\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("The Name of the Rose"))
                .andExpect(jsonPath("$.year").value(1980));
    }

    @Test
    void searchValidatesTopK() throws Exception {
        mvc.perform(get("/api/books/search").param("q", "dragon treasure").param("topK", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("the-hobbit"));
        mvc.perform(get("/api/books/search").param("q", "dragon").param("topK", "99"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.topK").exists());
    }
}
