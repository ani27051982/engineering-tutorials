package com.tutorials.controlplane.control;

import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.support.Buckets;
import com.tutorials.controlplane.support.Json;
import com.tutorials.controlplane.support.TimeSource;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The only way into the control plane: checks the login and the role of an operator, limits how
 * often they call, and writes every attempt to change something into the audit log.
 *
 * @author Animesh Kumar Dubey
 */
public final class AdminGateway {

    /** Longest body of a request, in bytes. */
    public static final int MAX_BODY = 16 << 10;
    /** Requests per second that one operator may send. */
    static final int PER_SECOND = 20;

    private final AdminTokens tokens;
    private final SettingsDatabase db;
    private final SettingsService service;
    private final Fleet fleet;
    private final AuditLog audit;
    private final Buckets buckets;
    private final Map<Integer, Long> answers = new TreeMap<>();

    /**
     * Creates the gateway.
     *
     * @param tokens  checks the logins
     * @param db      for looking at versions
     * @param service makes changes
     * @param fleet   for looking at the servers
     * @param audit   gets a line for every attempt to change something
     * @param clock   for the limit
     */
    public AdminGateway(AdminTokens tokens, SettingsDatabase db, SettingsService service, Fleet fleet, AuditLog audit,
                        TimeSource clock) {
        this.tokens = tokens;
        this.db = db;
        this.service = service;
        this.fleet = fleet;
        this.audit = audit;
        this.buckets = new Buckets(clock);
    }

    /**
     * Answers a request.
     *
     * @param request the request
     * @return the answer
     */
    public Http.Reply handle(Http.Request request) {
        String call = request.method() + " " + request.path();
        String who = AuditLog.NOBODY;
        Http.Reply reply;
        String reason = "ok";
        try {
            AdminTokens.Operator operator = tokens.check(request.bearer());
            who = operator.user();
            if (!buckets.take(who, PER_SECOND)) {
                throw new Rejected(429, "too_many_requests", "at most " + PER_SECOND + " calls per second");
            }
            if (request.body().length > MAX_BODY) {
                throw new Rejected(413, "too_large", "the body may have " + MAX_BODY + " bytes");
            }
            reply = Http.Reply.json(200, route(operator, request));
        } catch (Rejected e) {
            reason = e.reason();
            reply = Http.Reply.json(e.status(), Json.map("reason", reason, "error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            reason = "bad_request";
            reply = Http.Reply.json(400, Json.map("reason", reason, "error", String.valueOf(e.getMessage())));
        }
        if (!request.method().equals("GET")) {
            audit.add(who, call, reply.status() + " " + reason);
        }
        synchronized (answers) {
            answers.merge(reply.status(), 1L, Long::sum);
        }
        return reply;
    }

    /** @return answers so far by status */
    public Map<Integer, Long> answers() {
        synchronized (answers) {
            return new TreeMap<>(answers);
        }
    }

    private static void need(AdminTokens.Operator operator, Role role) {
        if (operator.role().compareTo(role) < 0) {
            throw new Rejected(403, "role", "this needs the role " + role.name().toLowerCase() + ", " + operator.user()
                    + " is " + operator.role().name().toLowerCase());
        }
    }

    private Map<String, Object> route(AdminTokens.Operator operator, Http.Request request) {
        String[] part = request.path().split("/");
        String call = request.method() + " " + (part.length > 2 ? part[2] : "")
                + (part.length > 4 ? "/" + part[4] : "");
        if (part.length < 3 || part.length > 5 || !part[1].equals("admin") || call.startsWith("GET ")
                && part.length != 3) {
            throw new Rejected(404, "unknown_path", "no such path");
        }
        need(operator, switch (call) {
            case "GET settings", "GET versions", "GET fleet", "GET audit" -> Role.VIEWER;
            case "POST drafts", "POST drafts/changes", "POST drafts/validate" -> Role.EDITOR;
            case "POST drafts/publish", "POST rollback", "POST promote", "POST skip" -> Role.PUBLISHER;
            default -> throw new Rejected(404, "unknown_path", "no such path");
        });
        Map<String, Object> body = request.body().length == 0 ? Map.of()
                : Json.parseFlat(new String(request.body(), StandardCharsets.UTF_8));
        switch (call) {
            case "GET settings" -> {
                return settings();
            }
            case "GET versions" -> {
                return Json.map("versions", db.all().stream().map(v -> Json.map("version", v.number(), "author",
                        v.author(), "note", v.note(), "at", v.at(), "entries", v.settings().entries())).toList());
            }
            case "GET fleet" -> {
                return Json.map("servers", fleet.reports().stream().map(r -> Json.parseFlat(r.text())).toList());
            }
            case "GET audit" -> {
                return Json.map("entries", audit.entries().stream().map(e -> Json.map("at", e.at(), "who", e.who(),
                        "what", e.what(), "outcome", e.outcome())).toList());
            }
            case "POST drafts" -> {
                long base = db.newest().number();
                return Json.map("draft", service.draft(), "madeFrom", base);
            }
            case "POST drafts/changes" -> {
                String key = service.change(number(part[3]), body);
                return key == null ? Json.map("changed", true)
                        : Json.map("changed", true, "key", key, "note", "this key is shown once");
            }
            case "POST drafts/validate" -> {
                List<String> problems = service.problems(number(part[3]));
                return Json.map("valid", problems.isEmpty(), "problems", problems);
            }
            case "POST drafts/publish" -> {
                boolean everywhere = flag(body, "everywhere");
                long version = service.publish(number(part[3]), flag(body, "confirmDeletion"), everywhere,
                        operator.user(), String.valueOf(body.getOrDefault("note", "")));
                return Json.map("version", version, "goesTo", everywhere ? "all servers" : "the first group");
            }
            case "POST rollback" -> {
                return Json.map("version", service.rollback(field(body, "to"), field(body, "expected"),
                        operator.user()), "goesTo", "all servers");
            }
            case "POST promote" -> {
                db.promote(field(body, "version"));
                return Json.map("version", field(body, "version"), "goesTo", "all servers");
            }
            default -> { // POST skip, the only one that is left
                db.skipTo(field(body, "to"));
                return Json.map("nextVersionIsAbove", field(body, "to"));
            }
        }
    }

    private Map<String, Object> settings() {
        SettingsDatabase.Version v = db.newest();
        Settings s = v.settings();
        return Json.map("version", v.number(), "firstGroup", db.wanted(Group.FIRST).number(), "allOthers",
                db.wanted(Group.REST).number(),
                "backends", s.backends().stream().map(b -> Json.map("name", b.name(), "addresses", b.addresses()))
                        .toList(),
                "routes", s.routes().stream().map(r -> Json.map("prefix", r.prefix(), "backend", r.backend(),
                        "onlyIf", r.onlyIf())).toList(),
                "switches", s.switches().stream().map(w -> Json.map("name", w.name(), "on", w.on())).toList(),
                "customers", s.customers().size());
    }

    private static long number(String text) {
        if (!text.matches("\\d{1,18}")) {
            throw new Rejected(404, "unknown_draft", "there is no draft " + text);
        }
        return Long.parseLong(text);
    }

    private static long field(Map<String, Object> body, String name) {
        if (body.get(name) instanceof Long n) {
            return n;
        }
        throw new Rejected(400, "bad_request", "the field " + name + " must be a whole number");
    }

    private static boolean flag(Map<String, Object> body, String name) {
        return body.getOrDefault(name, false).equals(true);
    }
}
