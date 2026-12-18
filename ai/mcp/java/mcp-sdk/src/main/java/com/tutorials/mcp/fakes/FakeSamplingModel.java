package com.tutorials.mcp.fakes;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CreateMessageRequest;
import io.modelcontextprotocol.spec.McpSchema.CreateMessageRequest.ContextInclusionStrategy;
import io.modelcontextprotocol.spec.McpSchema.CreateMessageResult;
import io.modelcontextprotocol.spec.McpSchema.ErrorCodes;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.SamplingMessage;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

/**
 * STAND-IN, not a real model: answers MCP <b>sampling</b> requests deterministically, the way a host
 * would forward them to its LLM. Used by lesson 04 and its tests so nothing needs an API key.
 *
 * <p>It also plays the host's <b>policy</b> role, which a real host must implement too: it refuses
 * requests that ask for context from all connected servers (a server must not be able to read what
 * other servers put in the conversation) and requests with an oversized token budget.
 *
 * <p>A real host would show the request to the user, call its model, and optionally let the user
 * edit the answer before returning it.
 *
 * @author Animesh Kumar Dubey
 */
public final class FakeSamplingModel implements Function<CreateMessageRequest, CreateMessageResult> {

    /** Model name reported back to the server. */
    public static final String MODEL = "fake-sampler-1";

    /** Largest {@code maxTokens} this host accepts from a server. */
    public static final int MAX_TOKENS = 200;

    private static final Pattern QUOTED = Pattern.compile("\"([^\"]+)\"");

    private final List<CreateMessageRequest> seen = new CopyOnWriteArrayList<>();

    @Override
    public CreateMessageResult apply(CreateMessageRequest request) {
        seen.add(request);
        if (request.includeContext() == ContextInclusionStrategy.ALL_SERVERS) {
            throw McpError.builder(ErrorCodes.INVALID_REQUEST)
                    .message("Host policy: servers may not request context from other servers").build();
        }
        if (request.maxTokens() != null && request.maxTokens() > MAX_TOKENS) {
            throw McpError.builder(ErrorCodes.INVALID_REQUEST)
                    .message("Host policy: maxTokens above " + MAX_TOKENS).build();
        }
        String prompt = lastUserText(request.messages());
        Matcher quoted = QUOTED.matcher(prompt);
        String subject = quoted.find() ? quoted.group(1) : "this book";
        String answer = "\"" + subject + "\": a classic that rewards every reader who picks it up.";
        return CreateMessageResult.builder(Role.ASSISTANT, answer, MODEL)
                .stopReason(CreateMessageResult.StopReason.END_TURN)
                .build();
    }

    /**
     * Every request received so far, in order (tests inspect the system prompt and budget).
     *
     * @return a live view
     */
    public List<CreateMessageRequest> requests() {
        return seen;
    }

    private static String lastUserText(List<SamplingMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            SamplingMessage m = messages.get(i);
            if (m.role() == Role.USER && m.content() instanceof TextContent text) {
                return text.text();
            }
        }
        return "";
    }
}
