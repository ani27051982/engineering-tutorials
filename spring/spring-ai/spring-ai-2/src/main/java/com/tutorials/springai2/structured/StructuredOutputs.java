package com.tutorials.springai2.structured;

import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.converter.ListOutputConverter;
import org.springframework.ai.converter.MapOutputConverter;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.stereotype.Service;

/**
 * Structured output: get Java objects instead of free text from the model.
 *
 * <p>How it works: a {@code StructuredOutputConverter} contributes "format instructions" (a JSON
 * schema, or "comma-separated values") that ChatClient appends to the user message, and then
 * parses the model's text into the target type. {@code entity(...)} does both steps; using a
 * converter by hand shows what happens inside.
 *
 * <p><b>Spring AI 2.x differences.</b> {@code BeanOutputConverter} now delegates to
 * {@code JsonSchemaGenerator}: numbers get OpenAPI-style {@code format} hints (our {@code year}
 * field is {@code "format": "int32"}, see the golden schema), and fields marked
 * {@code @JsonProperty(required = false)} are no longer listed as required. To post-process a schema
 * override {@code generateSchema()} ({@code postProcessSchema(JsonNode)} was removed). Parsing uses
 * Jackson 3. Since 2.1, {@code entity(...)} throws {@code ContentFilteredException} when the provider
 * filtered the answer instead of failing with a confusing JSON error.
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class StructuredOutputs {

    private final ChatClient chatClient;

    private final ChatModel chatModel;

    /**
     * Creates the service.
     *
     * @param builder   ChatClient builder
     * @param chatModel the model, for the "by hand" example
     */
    public StructuredOutputs(ChatClient.Builder builder, ChatModel chatModel) {
        this.chatClient = builder.build();
        this.chatModel = chatModel;
    }

    /**
     * One object: {@code entity(Class)} builds a BeanOutputConverter for the record.
     *
     * @param request what the user wants, e.g. "a fantasy book"
     * @return the parsed recommendation
     */
    public BookRecommendation recommend(String request) {
        return chatClient.prompt().user("Recommend " + request).call().entity(BookRecommendation.class);
    }

    /**
     * A generic type: {@code ParameterizedTypeReference} keeps the {@code List<...>} element type
     * that Java erases at runtime, so the schema becomes an array of objects.
     *
     * @param request what the user wants
     * @return several recommendations
     */
    public List<BookRecommendation> recommendSeveral(String request) {
        return chatClient.prompt()
                .user("Recommend " + request)
                .call()
                .entity(new ParameterizedTypeReference<List<BookRecommendation>>() {
                });
    }

    /**
     * Object plus metadata: {@code responseEntity} returns the parsed entity and the raw
     * ChatResponse (usage, model, finish reason) in one go.
     *
     * @param request what the user wants
     * @return response and entity together
     */
    public ResponseEntity<ChatResponse, BookRecommendation> recommendWithMetadata(String request) {
        return chatClient.prompt().user("Recommend " + request).call().responseEntity(BookRecommendation.class);
    }

    /**
     * The same as {@link #recommend(String)} without ChatClient: append the format, call the model,
     * convert the text. This is exactly what entity() does for you.
     *
     * @param request what the user wants
     * @return the parsed recommendation
     */
    public BookRecommendation recommendByHand(String request) {
        BeanOutputConverter<BookRecommendation> converter = new BeanOutputConverter<>(BookRecommendation.class);
        // getFormat() = "Your response should be in JSON format ... JSON Schema instance ...".
        String text = "Recommend " + request + "\n" + converter.getFormat();
        String json = chatModel.call(new Prompt(new UserMessage(text))).getResult().getOutput().getText();
        return converter.convert(json);
    }

    /**
     * A list of strings: the model answers "a, b, c" and the converter splits it.
     *
     * @param request what the user wants, e.g. "science fiction titles"
     * @return the titles
     */
    public List<String> titles(String request) {
        return chatClient.prompt()
                .user("List " + request)
                .call()
                .entity(new ListOutputConverter(new DefaultConversionService()));
    }

    /**
     * A map: the model answers with a JSON object of unknown keys.
     *
     * @param request what the user wants, e.g. "science fiction books and their authors"
     * @return title to author
     */
    public Map<String, Object> titlesToAuthors(String request) {
        return chatClient.prompt().user("List " + request).call().entity(new MapOutputConverter());
    }

    /**
     * The JSON schema the converter sends for {@link BookRecommendation}; worth reading once.
     *
     * @return the schema text
     */
    public String schema() {
        return new BeanOutputConverter<>(BookRecommendation.class).getJsonSchema();
    }
}
