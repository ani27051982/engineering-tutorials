package com.tutorials.controlplane;

import com.tutorials.controlplane.control.Role;
import com.tutorials.controlplane.control.Rollout;
import com.tutorials.controlplane.http.Door;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.support.Json;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * {@code make run}: the whole system on one machine. Customers use the given port. The admin
 * gateway, the stop list tool and a door for breaking things get free ports; their addresses and
 * all logins are in {@code <folder>/env}.
 *
 * @author Animesh Kumar Dubey
 */
public final class ControlPlaneApplication {

    private static final long ROUND_MS = 2_000;

    private ControlPlaneApplication() {
    }

    /**
     * Entry point.
     *
     * @param args the port, the folder, and {@code quiet} for no log lines
     * @throws IOException if a port or the folder cannot be used
     */
    public static void main(String[] args) throws IOException {
        Path dir = Path.of(args[1]);
        Platform platform = start(Integer.parseInt(args[0]), dir, args.length > 2, System.getenv());
        lab(platform, dir);
        System.out.println("customers: http://" + platform.customerAddress() + "   everything else: " + dir
                + "/env");
    }

    /**
     * Starts the system in a folder of its own, which is emptied first.
     *
     * @param port  port for the customers
     * @param dir   the folder
     * @param quiet true for no log lines
     * @param env   see {@link Secrets#from}
     * @return the running system
     * @throws IOException if a port or the folder cannot be used
     */
    public static Platform start(int port, Path dir, boolean quiet, Map<String, String> env) throws IOException {
        if (Files.exists(dir)) {
            // The database is in memory and starts again at version 1. An old store would be ahead of it.
            try (Stream<Path> old = Files.walk(dir)) {
                for (Path p : old.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(p);
                }
            }
        }
        Files.createDirectories(dir);
        return new Platform(new Platform.Config(dir, port, 4, Layout.standard(), ROUND_MS, 2_000, true,
                new Rollout.Rule(10_000, 20, 5, 0.05), Secrets.from(env), quiet ? line -> { } : System.out::println));
    }

    /**
     * Opens the door for breaking things, and writes down the logins, readable for this user only.
     *
     * @param platform the running system
     * @param dir      its folder
     * @return the door
     * @throws IOException if there is no port, or the file cannot be written
     */
    public static Door lab(Platform platform, Path dir) throws IOException {
        Door lab = new Door(0, 0, request -> breakSomething(platform, dir, request.path()));
        writeEnv(platform, dir, lab.address());
        return lab;
    }

    private static void writeEnv(Platform p, Path dir, String lab) throws IOException {
        Path file = Files.createFile(dir.resolve("env.new"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.write(file, List.of("SHOP=http://" + p.customerAddress(), "ADMIN=http://" + p.adminAddress(),
                "STOP_LIST=http://" + p.stopListAddress(), "LAB=http://" + lab,
                "ACME=" + p.customerKeys().get("acme"), "GLOBEX=" + p.customerKeys().get("globex"),
                "VIEWER=" + p.adminLogin("vera", Role.VIEWER), "EDITOR=" + p.adminLogin("eddie", Role.EDITOR),
                "PUBLISHER=" + p.adminLogin("pat", Role.PUBLISHER), "ON_CALL=" + p.stopListLogin()));
        // Whoever waits for this file must not find half of it.
        Files.move(file, dir.resolve("env"));
    }

    private static Http.Reply breakSomething(Platform p, Path dir, String path) {
        try {
            switch (path) {
                case "/control-plane/stop" -> p.stopControlPlane();
                case "/control-plane/start" -> {
                    p.startControlPlane();
                    // The admin gateway has a new port.
                    Path env = dir.resolve("env");
                    Files.write(env, Files.readAllLines(env).stream().map(line -> line.startsWith("ADMIN=")
                            ? "ADMIN=http://" + p.adminAddress() : line).toList());
                }
                case "/store/stop" -> p.stopStore();
                case "/store/start" -> p.startStore();
                case "/servers/restart" -> {
                    for (int i = 0; i < p.servers().size(); i++) {
                        p.restartServer(i);
                    }
                }
                default -> {
                    return Http.Reply.json(404, Json.map("error", "nothing to break at this path"));
                }
            }
            return Http.Reply.json(200, Json.map("done", path));
        } catch (IOException e) {
            return Http.Reply.json(500, Json.map("error", e.toString()));
        }
    }
}
