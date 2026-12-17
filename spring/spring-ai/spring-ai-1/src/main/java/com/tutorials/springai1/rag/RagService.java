package com.tutorials.springai1.rag;

import java.util.List;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.stereotype.Service;

import com.tutorials.springai1.etl.IngestionPipeline;

/**
 * Retrieval Augmented Generation: answer from your documents, not from the model's memory.
 *
 * <p>Two styles are shown. {@link QuestionAnswerAdvisor} is the compact one: search the vector store
 * with the user text and paste the hits into the prompt. {@link RetrievalAugmentationAdvisor} is the
 * modular one: pluggable query transformers, retrievers, joiners and augmenters. Both are advisors,
 * so RAG composes with memory, logging and tools.
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class RagService {

    private final ChatClient chatClient;

    private final VectorStore vectorStore;

    /**
     * Creates the service.
     *
     * @param builder     ChatClient builder
     * @param vectorStore the knowledge base
     */
    public RagService(ChatClient.Builder builder, VectorStore vectorStore) {
        this.chatClient = builder.build();
        this.vectorStore = vectorStore;
    }

    /**
     * Plain similarity search, no model involved: what the advisors do first.
     *
     * @param query free text
     * @param topK  number of hits
     * @return matching documents, best first, each with a score
     */
    public List<Document> search(String query, int topK) {
        return vectorStore.similaritySearch(SearchRequest.builder().query(query).topK(topK).build());
    }

    /**
     * RAG with QuestionAnswerAdvisor, restricted to policy documents by a metadata filter.
     *
     * @param question the user's question
     * @return the full response; metadata {@code qa_retrieved_documents} holds the documents used
     */
    public ChatResponse askPolicies(String question) {
        // Filters run inside the vector store, before similarity ranking, on document metadata.
        var policyOnly = new FilterExpressionBuilder().eq(IngestionPipeline.TYPE, "policy").build();
        QuestionAnswerAdvisor qa = QuestionAnswerAdvisor.builder(vectorStore)
                .searchRequest(SearchRequest.builder().topK(3).similarityThreshold(0.1).filterExpression(policyOnly).build())
                .build();
        return chatClient.prompt().advisors(qa).user(question).call().chatResponse();
    }

    /**
     * RAG with the modular RetrievalAugmentationAdvisor: a document retriever plus a query
     * augmenter that refuses politely when nothing relevant was found.
     *
     * @param question the user's question
     * @return the answer text
     */
    public String askModular(String question) {
        RetrievalAugmentationAdvisor rag = RetrievalAugmentationAdvisor.builder()
                .documentRetriever(VectorStoreDocumentRetriever.builder()
                        .vectorStore(vectorStore)
                        .similarityThreshold(0.3) // below this, a hit is considered irrelevant
                        .topK(3)
                        .build())
                // allowEmptyContext(false): with no documents, the prompt asks the model to decline
                // instead of answering from general knowledge (which may be a hallucination).
                .queryAugmenter(ContextualQueryAugmenter.builder().allowEmptyContext(false).build())
                .build();
        return chatClient.prompt().advisors(rag).user(question).call().content();
    }
}
