package regression;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.json.JsonMapper;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.core.io.ClassPathResource;

import com.tutorials.springai2.embedding.SemanticSearch;
import com.tutorials.springai2.etl.IngestionPipeline;
import com.tutorials.springai2.fake.FakeChatModel;
import com.tutorials.springai2.prompt.PromptTemplates;
import com.tutorials.springai2.structured.BookRecommendation;
import com.tutorials.springai2.tools.LibraryTools;
import com.tutorials.springai2.tools.ToolCallingService;

import support.Golden;
import support.TestModels;

/**
 * Golden copies of what the app sends to (or prepares for) the model: schemas, tool definitions,
 * rendered prompts and the ingested knowledge base. These are the easiest things to break silently
 * when upgrading Spring AI (the 2.0 schema generator changed "required" fields, for example).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenArtifactsTest {

    private final FakeChatModel model = TestModels.chatModel();

    @Test
    void beanOutputConverterSchema() {
        Golden.assertJsonMatches("schema-book-recommendation.json",
                new BeanOutputConverter<>(BookRecommendation.class).getJsonSchema());
    }

    @Test
    void toolDefinitionsSentToTheModel() throws Exception {
        ToolCallingService service = new ToolCallingService(TestModels.clientBuilder(model), model,
                new LibraryTools(TestModels.catalog()), ToolCallingManager.builder().build());
        JsonMapper json = JsonMapper.builder().build(); // Jackson 3: immutable, built once
        Map<String, Object> tools = new LinkedHashMap<>();
        for (String name : service.toolNames()) {
            tools.put(name, json.readTree(service.inputSchema(name)));
        }
        Golden.assertJsonMatches("tool-input-schemas.json", json.writeValueAsString(tools));
    }

    @Test
    void renderedPromptTemplate() {
        PromptTemplates templates = new PromptTemplates(model, TestModels.clientBuilder(model),
                new ClassPathResource("prompts/recommend.st"));
        Golden.assertMatches("prompt-recommend.txt", templates.render("mystery", "Frankenstein"));
    }

    @Test
    void ingestedKnowledgeBase() {
        IngestionPipeline pipeline = new IngestionPipeline(new ClassPathResource("docs/library-policies.txt"),
                new ClassPathResource("docs/books.json"), model);
        List<String> lines = new ArrayList<>();
        for (Document d : pipeline.ingestInto(docs -> { })) {
            lines.add(d.getId() + " | " + d.getMetadata().getOrDefault("excerpt_keywords", "-") + " | "
                    + d.getText().trim().replace("\n", " / "));
        }
        Golden.assertMatches("ingested-documents.txt", String.join("\n", lines));
    }

    @Test
    void embeddingSimilarities() {
        SemanticSearch search = new SemanticSearch(TestModels.embeddingModel(), TestModels.catalog());
        List<String> lines = new ArrayList<>();
        for (String query : List.of("a hacker in cyberspace", "pride and first impressions", "a medieval abbey")) {
            search.rankBooks(query, 2).forEach(m ->
                    lines.add(query + " -> " + m.book().id() + " " + String.format(java.util.Locale.ROOT, "%.4f", m.score())));
        }
        Golden.assertMatches("embedding-similarities.txt", String.join("\n", lines));
    }
}
