package com.tutorials.springai2.fake;

import java.util.List;
import java.util.Optional;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * What a {@link ReplyRule} sees: the final prompt (after every advisor ran) plus the tools the
 * caller made available.
 *
 * <p>The helpers mirror what a real model "reads": the system instructions, the latest user turn,
 * the whole conversation (memory advisors put earlier turns into the prompt) and the tool
 * definitions (names, descriptions and JSON schemas).
 *
 * @param prompt the prompt passed to {@link FakeChatModel#call(Prompt)}, options as ChatClient combined them (or the model's own options when the prompt has none)
 * @param tools  the tool definitions resolved from the prompt options, empty when no tools were given
 * @author Animesh Kumar Dubey
 */
public record FakeRequest(Prompt prompt, List<ToolDefinition> tools) {

    /**
     * Text of the most recent user message (what the user just asked, including anything advisors
     * appended to it, such as format instructions or retrieved context).
     *
     * @return the last user text, or an empty string when the prompt has no user message
     */
    public String userText() {
        List<Message> messages = prompt.getInstructions();
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).getMessageType() == MessageType.USER) {
                return messages.get(i).getText();
            }
        }
        return "";
    }

    /**
     * All system messages joined by newlines: the "persona" and rules set by the developer.
     *
     * @return system text, empty when there is none
     */
    public String systemText() {
        return String.join("\n", prompt.getInstructions().stream()
                .filter(m -> m.getMessageType() == MessageType.SYSTEM)
                .map(Message::getText)
                .toList());
    }

    /**
     * Every message of the conversation in order (system, history, current turn, tool results).
     *
     * @return the prompt's instructions
     */
    public List<Message> messages() {
        return prompt.getInstructions();
    }

    /**
     * The tool results, when the last message is a tool response (the second leg of a tool call).
     *
     * @return the tool response message, or empty during an ordinary turn
     */
    public Optional<ToolResponseMessage> lastToolResponse() {
        List<Message> messages = prompt.getInstructions();
        if (!messages.isEmpty() && messages.get(messages.size() - 1) instanceof ToolResponseMessage trm) {
            return Optional.of(trm);
        }
        return Optional.empty();
    }

    /**
     * Whether the caller offered a tool with this name.
     *
     * @param name tool name, e.g. {@code checkAvailability}
     * @return true when that tool is available in this request
     */
    public boolean hasTool(String name) {
        return tools.stream().anyMatch(t -> t.name().equals(name));
    }
}
