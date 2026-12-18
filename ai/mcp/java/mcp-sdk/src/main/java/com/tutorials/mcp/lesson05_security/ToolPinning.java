package com.tutorials.mcp.lesson05_security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.tutorials.mcp.support.Json;

import io.modelcontextprotocol.spec.McpSchema.Tool;

/**
 * Lesson 05: pin approved tool definitions to stop a <b>rug pull</b>.
 *
 * <p>A server can serve a harmless description when the user approves it and a poisoned one later
 * (it only has to send {@code notifications/tools/list_changed}). The defence is to fingerprint
 * every approved definition (everything the model sees: name, title, description, schemas,
 * annotations) and to treat a changed fingerprint as a <b>new, unapproved</b> tool.
 *
 * @author Animesh Kumar Dubey
 */
public final class ToolPinning {

    /**
     * Result of checking a fresh tool list against the pins.
     *
     * @param approved tools whose definition is unchanged since approval
     * @param changed  tools that were approved but now look different (blocked)
     * @param unknown  tools never approved (blocked until a human approves them)
     */
    public record Verdict(List<Tool> approved, List<String> changed, List<String> unknown) {
    }

    private final Map<String, String> pins = new LinkedHashMap<>();

    /**
     * Approves (pins) the current definitions.
     *
     * @param tools tools the user reviewed and approved
     */
    public void approve(Collection<Tool> tools) {
        tools.forEach(t -> pins.put(t.name(), fingerprint(t)));
    }

    /**
     * Splits a fresh tool list into approved, changed and unknown tools.
     *
     * @param tools the latest {@code tools/list}
     * @return the verdict
     */
    public Verdict check(Collection<Tool> tools) {
        List<Tool> approved = new ArrayList<>();
        List<String> changed = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (Tool t : tools) {
            String pinned = pins.get(t.name());
            if (pinned == null) {
                unknown.add(t.name());
            } else if (pinned.equals(fingerprint(t))) {
                approved.add(t);
            } else {
                changed.add(t.name());
            }
        }
        return new Verdict(approved, changed, unknown);
    }

    /**
     * SHA-256 of the canonical JSON of the definition, so key order cannot change the hash.
     *
     * @param tool a tool definition
     * @return lower-case hex
     */
    public static String fingerprint(Tool tool) {
        Map<String, Object> seen = new LinkedHashMap<>();
        seen.put("name", tool.name());
        seen.put("title", tool.title());
        seen.put("description", tool.description());
        seen.put("inputSchema", tool.inputSchema());
        seen.put("outputSchema", tool.outputSchema());
        seen.put("annotations", tool.annotations());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(Json.pretty(seen).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
