package com.tutorials.springai2.web;

import java.util.List;

import jakarta.validation.Valid;

import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.tutorials.springai2.chatclient.ChatClientBasics;
import com.tutorials.springai2.embedding.SemanticSearch;
import com.tutorials.springai2.memory.ConversationService;
import com.tutorials.springai2.rag.RagService;
import com.tutorials.springai2.structured.BookRecommendation;
import com.tutorials.springai2.structured.StructuredOutputs;
import com.tutorials.springai2.tools.ToolCallingService;
import com.tutorials.springai2.web.ApiModels.Answer;
import com.tutorials.springai2.web.ApiModels.ChatMessage;
import com.tutorials.springai2.web.ApiModels.HistoryEntry;
import com.tutorials.springai2.web.ApiModels.Question;
import com.tutorials.springai2.web.ApiModels.SearchHit;
import com.tutorials.springai2.web.ApiModels.SearchQuery;
import com.tutorials.springai2.web.ApiModels.SourcedAnswer;
import com.tutorials.springai2.web.ApiModels.ToolQuestion;

/**
 * REST facade of the library assistant: one endpoint per AI feature.
 *
 * <p>Controllers stay thin: validate input, call a feature service, map the result to a DTO. The
 * AI code never sees HTTP, so it is unit-testable without a server and reusable from a CLI or a
 * message listener.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
@RequestMapping("/api")
@Validated
public class AssistantController {

    private final ChatClientBasics basics;

    private final ConversationService conversations;

    private final StructuredOutputs structured;

    private final ToolCallingService tools;

    private final RagService rag;

    private final SemanticSearch search;

    /**
     * Creates the controller (constructor injection: all dependencies are required and final).
     *
     * @param basics        ChatClient basics
     * @param conversations session memory (Spring AI 2.1)
     * @param structured    structured output
     * @param tools         tool calling
     * @param rag           retrieval augmented generation
     * @param search        embeddings
     */
    public AssistantController(ChatClientBasics basics, ConversationService conversations,
                               StructuredOutputs structured, ToolCallingService tools, RagService rag,
                               SemanticSearch search) {
        this.basics = basics;
        this.conversations = conversations;
        this.structured = structured;
        this.tools = tools;
        this.rag = rag;
        this.search = search;
    }

    /**
     * Single question, librarian persona.
     *
     * @param body the question
     * @return the answer
     */
    @PostMapping("/assistant/ask")
    public Answer ask(@Valid @RequestBody Question body) {
        return new Answer(basics.askLibrarian(body.question()));
    }

    /**
     * One turn of a remembered conversation.
     *
     * <p>This demo has no login, so whoever knows or guesses a conversation id can read and continue
     * that conversation. A real app takes the user from the security context and checks that the
     * conversation belongs to them (here and in {@link #history}).
     *
     * @param conversationId conversation key from the URL
     * @param body           the message
     * @return the answer
     */
    @PostMapping("/assistant/chat/{conversationId}")
    public Answer chat(@PathVariable String conversationId, @Valid @RequestBody ChatMessage body) {
        return new Answer(conversations.chat(conversationId, body.message()));
    }

    /**
     * What the assistant remembers of a conversation.
     *
     * @param conversationId conversation key
     * @return messages, oldest first
     */
    @GetMapping("/assistant/chat/{conversationId}/history")
    public List<HistoryEntry> history(@PathVariable String conversationId) {
        return conversations.history(conversationId).stream()
                .map(m -> new HistoryEntry(m.getMessageType().getValue(), m.getText()))
                .toList();
    }

    /**
     * Structured output straight to JSON: the record the model filled is the response body.
     *
     * @param body what to recommend, e.g. "a fantasy book"
     * @return the recommendation
     */
    @PostMapping("/assistant/recommend")
    public BookRecommendation recommend(@Valid @RequestBody Question body) {
        return structured.recommend(body.question());
    }

    /**
     * A question the model may answer with tools.
     *
     * @param body question and member id
     * @return the answer
     */
    @PostMapping("/assistant/tools")
    public Answer withTools(@Valid @RequestBody ToolQuestion body) {
        return new Answer(tools.ask(body.question(), body.memberId()));
    }

    /**
     * A question answered from the library policies, with the ids of the documents used.
     *
     * @param body the question
     * @return answer and sources
     */
    @PostMapping("/assistant/rag")
    public SourcedAnswer askPolicies(@Valid @RequestBody Question body) {
        ChatResponse response = rag.askPolicies(body.question());
        // QuestionAnswerAdvisor puts the retrieved documents into the response metadata.
        List<Document> docs = response.getMetadata().get(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS);
        List<String> ids = docs == null ? List.of() : docs.stream().map(Document::getId).toList();
        return new SourcedAnswer(response.getResult().getOutput().getText(), ids);
    }

    /**
     * Semantic search over book summaries.
     *
     * @param query validated query parameters ({@code ?q=...&topK=3})
     * @return hits, best first
     */
    @GetMapping("/books/search")
    public List<SearchHit> searchBooks(@Valid SearchQuery query) {
        return search.rankBooks(query.q(), query.topKOrDefault()).stream()
                .map(m -> new SearchHit(m.book().id(), m.book().title(), Math.round(m.score() * 1000) / 1000.0))
                .toList();
    }
}
