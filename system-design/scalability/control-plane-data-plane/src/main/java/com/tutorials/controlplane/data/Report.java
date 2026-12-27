package com.tutorials.controlplane.data;

import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.support.Json;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

/**
 * What a data server tells the control plane about itself, as one small object in the store.
 *
 * @param server   its name
 * @param group    its group
 * @param version  the settings that it serves from, 0 if it has none
 * @param requests requests answered with this version
 * @param failed   how many of them got an error (status 400 or more, without 401 and 429)
 * @param away     how many of them were turned away (401 or 429)
 * @param refused  why the last file was refused, or an empty text
 * @param at       when it was written, on the clock of the server
 * @author Animesh Kumar Dubey
 */
public record Report(String server, Group group, long version, long requests, long failed, long away, String refused,
                     long at) {

    /** How the names of all reports begin. */
    public static final String PREFIX = "report-";

    /** @return the report as JSON */
    public String text() {
        return Json.write(Json.map("server", server, "group", group.name(), "version", version, "requests", requests,
                "failed", failed, "away", away, "refused", refused, "at", at));
    }

    /**
     * Reads a report.
     *
     * @param bytes the object
     * @return the report, empty if it is damaged
     */
    public static Optional<Report> parse(byte[] bytes) {
        try {
            Map<String, Object> f = Json.parseFlat(new String(bytes, StandardCharsets.UTF_8));
            return Optional.of(new Report((String) f.get("server"), Group.valueOf((String) f.get("group")),
                    (Long) f.get("version"), (Long) f.get("requests"), (Long) f.get("failed"),
                    (Long) f.get("away"), (String) f.get("refused"), (Long) f.get("at")));
        } catch (IllegalArgumentException | ClassCastException | NullPointerException e) {
            return Optional.empty();
        }
    }
}
