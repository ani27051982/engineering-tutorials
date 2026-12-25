package com.tutorials.controlplane.data;

import com.tutorials.controlplane.http.Door;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.metrics.Histogram;
import com.tutorials.controlplane.metrics.PrometheusText;
import com.tutorials.controlplane.support.Json;
import com.tutorials.controlplane.support.Loop;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * One server of the data plane: a {@link DataGateway} behind a port, and the {@link Agent} in its
 * own threads next to it.
 *
 * @author Animesh Kumar Dubey
 */
public final class DataServer implements AutoCloseable {

    private final Agent agent;
    private final DataGateway gateway;
    private final Histogram seconds = new Histogram();
    private final Door door;
    private final List<Loop> loops;

    /**
     * Starts the server: first the settings, then the port.
     *
     * @param agent   keeps the settings; not started yet
     * @param gateway answers the requests
     * @param threads false if somebody else calls {@link #round}, as tests do
     * @param log     told about the start and about rounds that fail
     * @throws IOException if there is no port
     */
    public DataServer(Agent agent, DataGateway gateway, boolean threads, Consumer<String> log) throws IOException {
        this.agent = agent;
        this.gateway = gateway;
        agent.start();
        log.accept(Json.write(Json.map("msg", "started", "state", health())));
        this.door = new Door(0, DataGateway.MAX_BODY, this::answer);
        String name = agent.config().server();
        // The stop list has its own loop, five times as fast: its file is small, and it is about keys that must go.
        this.loops = threads ? List.of(new Loop(name + "-settings", agent::nextDelayMs, this::round, log),
                new Loop(name + "-stop-list", () -> agent.nextDelayMs() / 5, agent::pollStopList, log)) : List.of();
    }

    /**
     * One round of the agent for the settings, and the report about it.
     *
     * @return what came of it
     */
    public Agent.Outcome round() {
        Agent.Outcome outcome = agent.poll();
        if (outcome == Agent.Outcome.IN_USE) {
            gateway.forgetOldServers(agent.live());
        }
        long[] counts = gateway.sinceLastChange();
        agent.report(counts[0], counts[1]);
        return outcome;
    }

    private Http.Reply answer(Http.Request request) {
        long began = System.nanoTime();
        Http.Reply reply = switch (request.path()) {
            case "/health" -> Http.Reply.json(200, health());
            case "/ready" -> Http.Reply.json(agent.ready() ? 200 : 503, Json.map("ready", agent.ready()));
            default -> gateway.handle(request);
        };
        seconds.add((System.nanoTime() - began) / 1e9);
        return reply;
    }

    /** @return what an operator wants to know about this server */
    public Map<String, Object> health() {
        Live live = agent.live();
        return Json.map("server", agent.config().server(), "group", agent.config().checks().group().label(),
                "ready", live != null, "settings", live == null ? 0 : live.version(), "from",
                live == null ? "nowhere" : live.source().name().toLowerCase(), "ageSeconds", agent.ageMs() / 1000,
                "stopList", agent.stopListVersion(), "problem", agent.problem(), "openBreakers",
                gateway.openBreakers());
    }

    /**
     * Adds the values of this server to the metrics.
     *
     * @param m    where to add them
     * @param name the metric to add
     */
    public void metric(PrometheusText m, String name) {
        String server = "server=\"" + agent.config().server() + "\"";
        switch (name) {
            case "gateway_ready" -> m.value(name, server, agent.ready() ? 1 : 0);
            case "gateway_settings_version" -> m.value(name, server + ",group=\""
                    + agent.config().checks().group().label() + "\"", agent.ready() ? agent.live().version() : 0);
            case "gateway_settings_age_seconds" -> m.value(name, server, agent.ageMs() / 1000.0);
            case "gateway_settings_rounds_total" -> m.values(name, server, "outcome", agent.rounds());
            case "gateway_settings_refused_total" -> m.values(name, server, "check", agent.refusals());
            case "gateway_stop_list_version" -> m.value(name, server, agent.stopListVersion());
            case "gateway_open_breakers" -> m.value(name, server, gateway.openBreakers().size());
            case "gateway_request_seconds" -> m.histogram(name, server, seconds);
            default -> gateway.answers().forEach((labels, n) -> m.value(name, server + "," + labels, n));
        }
    }

    /** @return the agent */
    public Agent agent() {
        return agent;
    }

    /** @return the gateway */
    public DataGateway gateway() {
        return gateway;
    }

    /** @return {@code host:port} */
    public String address() {
        return door.address();
    }

    /** Stops the server at once. What it knows is gone, except for the files on its disk. */
    @Override
    public void close() {
        door.close();
        loops.forEach(Loop::close);
    }
}
