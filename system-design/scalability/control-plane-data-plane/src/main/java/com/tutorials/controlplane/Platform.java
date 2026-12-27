package com.tutorials.controlplane;

import com.tutorials.controlplane.backend.ShopBackend;
import com.tutorials.controlplane.control.AdminGateway;
import com.tutorials.controlplane.control.AdminTokens;
import com.tutorials.controlplane.control.ControlPlane;
import com.tutorials.controlplane.control.Rejected;
import com.tutorials.controlplane.control.Rollout;
import com.tutorials.controlplane.control.Role;
import com.tutorials.controlplane.control.SettingsDatabase;
import com.tutorials.controlplane.control.StopListTool;
import com.tutorials.controlplane.data.Agent;
import com.tutorials.controlplane.data.DataGateway;
import com.tutorials.controlplane.data.DataServer;
import com.tutorials.controlplane.data.FileDisk;
import com.tutorials.controlplane.data.HopSigner;
import com.tutorials.controlplane.data.HttpBackendCaller;
import com.tutorials.controlplane.data.Report;
import com.tutorials.controlplane.http.Door;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.metrics.PrometheusText;
import com.tutorials.controlplane.settings.ApiKey;
import com.tutorials.controlplane.settings.Backend;
import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.FeatureSwitch;
import com.tutorials.controlplane.settings.FileChecks;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Route;
import com.tutorials.controlplane.settings.Rules;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.settings.StopList;
import com.tutorials.controlplane.settings.TrustedKeys;
import com.tutorials.controlplane.store.DirectoryObjectStore;
import com.tutorials.controlplane.store.HttpObjectStore;
import com.tutorials.controlplane.store.ObjectStoreServer;
import com.tutorials.controlplane.store.StoreRights;
import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.Json;
import com.tutorials.controlplane.support.Loop;
import com.tutorials.controlplane.support.StepHook;
import com.tutorials.controlplane.support.TimeSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The whole system in one process, on ports of 127.0.0.1: the object store, the admin system, the
 * stop list tool, the data servers behind a load balancer, and three shop services. Each part can
 * be switched off and on again, the way an outage or a restart would do it.
 *
 * @author Animesh Kumar Dubey
 */
public final class Platform implements AutoCloseable {

    /**
     * How to run it.
     *
     * @param dir       an empty folder for the object store and the disks of the data servers
     * @param port      port for the customers, 0 for a free one
     * @param servers   number of data servers; the first of them forms the first group
     * @param layout    slots of the settings file
     * @param roundMs   time between two rounds of the publisher, and of each agent
     * @param timeoutMs longest time for a request. A call to the object store gets half of it
     * @param threads   false if the caller makes the rounds, as tests do
     * @param rule      how the rollout controller judges
     * @param secrets   the keys
     * @param log       receives one line of JSON for each event
     */
    public record Config(Path dir, int port, int servers, Layout layout, long roundMs, long timeoutMs,
                         boolean threads, Rollout.Rule rule, Secrets secrets, Consumer<String> log) {
    }

    private final Config config;
    private final TimeSource clock = TimeSource.system();
    private final DirectoryObjectStore objects;
    private final StoreRights rights = new StoreRights();
    private final String publisherPassword = Secrets.randomText();
    private final String stopListPassword = Secrets.randomText();
    private final Map<Group, byte[]> builtIn = new EnumMap<>(Group.class);
    private final Map<String, Door> backends = new LinkedHashMap<>();
    private final Map<String, String> customerKeys = new LinkedHashMap<>();
    private final List<HttpObjectStore> serverStores = new ArrayList<>();
    private final List<DataServer> servers = new CopyOnWriteArrayList<>();
    private final SettingsDatabase db;
    private final AdminTokens adminTokens;
    private final AdminTokens stopTokens;
    private final Door stopDoor;
    private final Door frontDoor;
    private volatile String storeAddress;
    private Door storeDoor;
    private ControlPlane control;
    private Door adminDoor;
    private Loop controlLoop;
    private int starts;

    /**
     * Starts everything.
     *
     * @param config how
     * @throws IOException if a port or a folder cannot be used
     */
    public Platform(Config config) throws IOException {
        this.config = config;
        objects = new DirectoryObjectStore(config.dir().resolve("store"));
        rights.allow(publisherPassword, "*").allow(stopListPassword, StopListTool.OBJECT);
        startStore();

        for (String name : List.of("catalog", "orders", "payments")) {
            for (int i = 1; i <= 2; i++) {
                String server = name + "-" + i;
                ShopBackend backend = new ShopBackend(name, server, hop(), () -> backends.get(server).address());
                backends.put(server, new Door(0, DataGateway.MAX_BODY, backend::handle));
            }
        }
        Settings first = firstSettings();
        db = new SettingsDatabase(first, clock);
        for (Group group : Group.values()) {
            // What the build of a release would do: put the settings of that day into the image.
            builtIn.put(group, SettingsFile.write(config.layout(), group, 1, clock.nowMs(), 0, first,
                    config.secrets().settings()).bytes());
        }
        adminTokens = new AdminTokens(config.secrets().admin(), clock);
        startControlPlane();
        control.round();

        for (int i = 0; i < config.servers(); i++) {
            String password = Secrets.randomText();
            rights.allow(password, Report.PREFIX + "gateway-" + (i + 1));
            serverStores.add(new HttpObjectStore(() -> storeAddress, password, config.timeoutMs() / 2));
            servers.add(startServer(i));
        }
        stopTokens = new AdminTokens(config.secrets().stopDoor(), clock);
        StopListTool tool = new StopListTool(new HttpObjectStore(() -> storeAddress, stopListPassword,
                config.timeoutMs() / 2), config.secrets().stopList(), clock, checks(Group.REST));
        stopDoor = new Door(0, AdminGateway.MAX_BODY, request -> stopKey(tool, request));
        FrontDoor balancer = new FrontDoor(() -> servers.stream().map(DataServer::address).toList(),
                2 * config.timeoutMs());
        frontDoor = new Door(config.port(), DataGateway.MAX_BODY, request -> switch (request.path()) {
            case "/health" -> health();
            case "/metrics" -> Http.Reply.text(200, metrics());
            default -> balancer.handle(request);
        });
    }

    private HopSigner hop() {
        return new HopSigner(config.secrets().hop(), clock);
    }

    private FileChecks checks(Group group) {
        return new FileChecks(config.layout(), new TrustedKeys(config.secrets().settings().publicKey()), group);
    }

    private Settings firstSettings() {
        List<Backend> services = List.of("catalog", "orders", "payments").stream().map(name -> new Backend(name,
                List.of(backends.get(name + "-1").address(), backends.get(name + "-2").address()))).toList();
        List<Customer> customers = new ArrayList<>();
        for (String name : List.of("acme", "globex")) {
            String key = Secrets.randomText();
            customerKeys.put(name, key);
            customers.add(new Customer(name, name.equals("acme") ? "gold" : "basic", name.equals("acme")
                    ? Rules.MAX_PER_SECOND : 5,
                    new ApiKey(Hashing.sha256Hex(key), 0), null));
        }
        return new Settings(services, List.of(new Route("/catalog", "catalog", ""),
                new Route("/catalog/gift-cards", "catalog", "gift-cards"), new Route("/orders", "orders", ""),
                new Route("/payments", "payments", "")), customers, List.of(new FeatureSwitch("gift-cards", false)));
    }

    private DataServer startServer(int i) throws IOException {
        String name = "gateway-" + (i + 1);
        Group group = i == 0 ? Group.FIRST : Group.REST;
        Agent agent = new Agent(new Agent.Config(name, new FileDisk(config.dir().resolve("disk-" + name),
                StepHook.none()), config.roundMs(),
                builtIn.get(group), checks(group), new TrustedKeys(config.secrets().stopList().publicKey())),
                serverStores.get(i), clock, new Random(), StepHook.none());
        DataGateway gateway = new DataGateway(agent::live, agent::stopped, new HttpBackendCaller(
                config.timeoutMs()), hop(), clock, Secrets::randomText, config.log(), config.timeoutMs());
        return new DataServer(agent, gateway, config.threads(), config.log());
    }

    /** The stop list tool has a door of its own: it must work when the admin system does not. */
    private Http.Reply stopKey(StopListTool tool, Http.Request request) {
        String who = "unknown";
        Object whom = "";
        String outcome;
        Http.Reply reply;
        try {
            who = stopTokens.check(request.bearer()).user();
            Map<String, Object> body = Json.parseFlat(new String(request.body(), StandardCharsets.UTF_8));
            String call = request.method() + " " + request.path();
            whom = body.getOrDefault("customer", "");
            long version;
            if (call.equals("POST /stop") && body.get("customer") instanceof String customer) {
                version = tool.stopCustomer(customer);
            } else if (call.equals("POST /stop") && body.get("key") instanceof String key) {
                version = tool.stopKey(key);
            } else if (call.equals("POST /allow") && body.get("customer") instanceof String customer) {
                version = tool.allowCustomer(customer);
            } else if (call.equals("POST /allow") && Boolean.TRUE.equals(body.get("unused"))) {
                version = tool.allowUnused();
            } else {
                throw new Rejected(400, "bad_request", "use POST /stop with a customer or a key, or POST /allow with a "
                        + "customer or with unused");
            }
            outcome = "version " + version;
            reply = Http.Reply.json(200, Json.map("stopList", version));
        } catch (Rejected e) {
            outcome = e.reason();
            reply = Http.Reply.json(e.status(), Json.map("reason", e.reason(), "error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            outcome = "bad_request";
            reply = Http.Reply.json(400, Json.map("reason", "bad_request", "error", String.valueOf(e.getMessage())));
        }
        // The audit log is a part of the admin system, and that may be away. No key gets into this line.
        config.log().accept(Json.write(Json.map("msg", "stop list", "who", who, "what", request.path(), "customer",
                whom, "outcome", outcome)));
        return reply;
    }

    // ---- switching parts off and on ------------------------------------------------------------

    /**
     * Starts the object store again, on another port. What is in it has survived.
     *
     * @throws IOException if there is no port
     */
    public synchronized void startStore() throws IOException {
        storeDoor = ObjectStoreServer.open(objects, rights, config.layout().fileSize() + StopList.FILE_SIZE);
        storeAddress = storeDoor.address();
    }

    /** Takes the object store away. */
    public synchronized void stopStore() {
        storeDoor.close();
    }

    /**
     * Starts the admin system, with the database it had before.
     *
     * @throws IOException if there is no port
     */
    public synchronized void startControlPlane() throws IOException {
        if (adminDoor != null) {
            stopControlPlane(); // there is only one; stopping it twice does no harm
        }
        control = new ControlPlane(new ControlPlane.Parts(db, new HttpObjectStore(() -> storeAddress,
                publisherPassword, config.timeoutMs() / 2), checks(Group.REST), config.secrets().settings(),
                adminTokens, clock, Secrets::randomText, config.rule(), 3 * config.roundMs()), "start-" + ++starts);
        adminDoor = new Door(0, AdminGateway.MAX_BODY, control.admin()::handle);
        ControlPlane now = control;
        controlLoop = config.threads() ? new Loop("control-plane", config::roundMs, now::round, config.log()) : null;
    }

    /** Takes the admin system away: its gateway, both publishers and the rollout controller. */
    public synchronized void stopControlPlane() {
        adminDoor.close();
        if (controlLoop != null) {
            controlLoop.close();
        }
    }

    /**
     * Ends a data server and starts it again. It has lost its memory, and its port changes.
     *
     * @param i which one, from 0
     * @throws IOException if there is no port
     */
    public synchronized void restartServer(int i) throws IOException {
        servers.get(i).close();
        servers.set(i, startServer(i));
    }

    /**
     * Ends one server of a shop service for good.
     *
     * @param server such as {@code orders-1}
     */
    public synchronized void stopBackend(String server) {
        backends.get(server).close();
    }

    // ---- looking at it --------------------------------------------------------------------------

    private Http.Reply health() {
        long ready = servers.stream().filter(s -> s.agent().ready()).count();
        return Http.Reply.json(ready > 0 ? 200 : 503, Json.map("status", ready > 0 ? "ok" : "no server is ready",
                "servers", servers.stream().map(DataServer::health).toList()));
    }

    private String metrics() {
        PrometheusText m = new PrometheusText();
        String[][] perServer = {
            {"gateway_requests_total", "counter", "Requests by route and status."},
            {"gateway_request_seconds", "histogram", "Time to answer, backend included."},
            {"gateway_ready", "gauge", "1 if the server has settings to serve from."},
            {"gateway_settings_version", "gauge", "Version of the settings in use."},
            {"gateway_settings_age_seconds", "gauge", "Time since the publisher wrote the file in use."},
            {"gateway_settings_rounds_total", "counter", "Rounds of the agent by outcome."},
            {"gateway_settings_refused_total", "counter", "Refused settings files by the check that they failed."},
            {"gateway_stop_list_version", "gauge", "Version of the stop list in use."},
            {"gateway_open_breakers", "gauge", "Backend servers that get no requests at the moment."}};
        for (String[] metric : perServer) {
            m.metric(metric[0], metric[1], metric[2]);
            servers.forEach(s -> s.metric(m, metric[0]));
        }
        ControlPlane now = controlPlane();
        m.metric("settings_wanted_version", "gauge", "Version that a group of servers should have.");
        for (Group g : Group.values()) {
            m.value("settings_wanted_version", "group=\"" + g.label() + "\"", db.wanted(g).number());
        }
        m.metric("publisher_rounds_total", "counter", "Rounds of the publishers by outcome.");
        for (int i = 0; i < now.publishers().size(); i++) {
            m.values("publisher_rounds_total", "publisher=\"" + (i + 1) + "\"", "outcome",
                    now.publishers().get(i).outcomes());
        }
        m.metric("admin_requests_total", "counter", "Calls to the admin gateway by status.");
        m.values("admin_requests_total", "", "status", now.admin().answers());
        return m.text();
    }

    /** @return the admin system that runs now, or ran last */
    public synchronized ControlPlane controlPlane() {
        return control;
    }

    /** @return the settings database */
    public SettingsDatabase database() {
        return db;
    }

    /** @return the data servers that run now */
    public List<DataServer> servers() {
        return List.copyOf(servers);
    }

    /** @return calls of all data servers to the object store so far */
    public long storeCallsOfServers() {
        return serverStores.stream().mapToLong(HttpObjectStore::calls).sum();
    }

    /** @return what is in the object store, without its server */
    public DirectoryObjectStore objects() {
        return objects;
    }

    /** @return address of the object store with the right to publish; for tests that need a publisher of their own */
    public HttpObjectStore publisherStore() {
        return new HttpObjectStore(() -> storeAddress, publisherPassword, config.timeoutMs() / 2);
    }

    /** @return the keys of the first two customers, by name */
    public Map<String, String> customerKeys() {
        return Map.copyOf(customerKeys);
    }

    /**
     * Makes a login for the admin gateway.
     *
     * @param user name of the operator
     * @param role what they may do
     * @return the token, good for eight hours
     */
    public String adminLogin(String user, Role role) {
        return adminTokens.issue(user, role, 8 * 3_600_000L);
    }

    /** @return a login for the stop list tool, good for eight hours */
    public String stopListLogin() {
        return stopTokens.issue("on-call", Role.PUBLISHER, 8 * 3_600_000L);
    }

    /** @return {@code host:port} for the customers */
    public String customerAddress() {
        return frontDoor.address();
    }

    /** @return {@code host:port} for the operators. It changes when the admin system is restarted */
    public synchronized String adminAddress() {
        return adminDoor.address();
    }

    /** @return {@code host:port} of the stop list tool */
    public String stopListAddress() {
        return stopDoor.address();
    }

    /** Stops everything. */
    @Override
    public void close() {
        frontDoor.close();
        stopDoor.close();
        stopControlPlane();
        servers.forEach(DataServer::close);
        backends.values().forEach(Door::close);
        stopStore();
    }
}
