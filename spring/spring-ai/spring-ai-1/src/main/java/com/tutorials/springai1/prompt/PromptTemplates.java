package com.tutorials.springai1.prompt;

import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.chat.prompt.SystemPromptTemplate;
import org.springframework.ai.template.st.StTemplateRenderer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * Prompt templates: prompts as reusable text with placeholders instead of string concatenation.
 *
 * <p>Spring AI renders templates with a {@code TemplateRenderer}; the default
 * {@link StTemplateRenderer} uses StringTemplate syntax ({@code {name}}). Since 1.0 the delimiters
 * are configurable, which matters when the prompt itself contains braces (JSON examples!).
 * Templates can come from strings or from {@link Resource}s such as {@code classpath:/prompts/*.st},
 * so prompt wording can be reviewed like any other file.
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class PromptTemplates {

    private final ChatModel chatModel;

    private final ChatClient chatClient;

    /** Template loaded from src/main/resources/prompts/recommend.st. */
    private final Resource recommendTemplate;

    /**
     * Creates the service.
     *
     * @param chatModel         the model, used directly to show the low-level Prompt API
     * @param builder           ChatClient builder, used to show templates through the fluent API
     * @param recommendTemplate the template file, injected by Spring as a Resource
     */
    public PromptTemplates(ChatModel chatModel, ChatClient.Builder builder,
                           @Value("classpath:/prompts/recommend.st") Resource recommendTemplate) {
        this.chatModel = chatModel;
        this.chatClient = builder.build();
        this.recommendTemplate = recommendTemplate;
    }

    /**
     * Renders a template to a plain string (no model call): handy to unit-test prompt wording.
     *
     * @param genre genre to ask for
     * @param liked a book the reader liked
     * @return the rendered prompt text
     */
    public String render(String genre, String liked) {
        PromptTemplate template = PromptTemplate.builder()
                .resource(recommendTemplate)
                .variables(Map.of("genre", genre, "liked", liked))
                .build();
        return template.render();
    }

    /**
     * Low-level API: build a {@link Prompt} from a system template and a user template and send it
     * straight to the {@link ChatModel}.
     *
     * @param genre genre to ask for
     * @param liked a book the reader liked
     * @return the model's answer
     */
    public String recommendWithModel(String genre, String liked) {
        // A SystemPromptTemplate produces a SystemMessage; a PromptTemplate produces a UserMessage.
        Message system = new SystemPromptTemplate("You are a {style} librarian.").createMessage(Map.of("style", "concise"));
        Message user = PromptTemplate.builder().resource(recommendTemplate).build()
                .createMessage(Map.of("genre", genre, "liked", liked));
        return chatModel.call(new Prompt(List.of(system, user))).getResult().getOutput().getText();
    }

    /**
     * Fluent API: the user spec takes the template text and its parameters; ChatClient renders it.
     *
     * @param genre genre to ask for
     * @param liked a book the reader liked
     * @return the model's answer
     */
    public String recommendWithClient(String genre, String liked) {
        return chatClient.prompt()
                .user(u -> u.text(recommendTemplate).param("genre", genre).param("liked", liked))
                .call()
                .content();
    }

    /**
     * Custom delimiters: {@code <genre>} instead of {@code {genre}}, so literal braces in the prompt
     * (here a JSON example) are left alone instead of breaking the renderer.
     *
     * @param genre genre to ask for
     * @return the rendered text, with the JSON braces intact
     */
    public String renderWithAngleBrackets(String genre) {
        PromptTemplate template = PromptTemplate.builder()
                .renderer(StTemplateRenderer.builder().startDelimiterToken('<').endDelimiterToken('>').build())
                .template("Recommend a <genre> book. Reply like {\"title\": \"...\"}.")
                .variables(Map.of("genre", genre))
                .build();
        return template.render();
    }
}
