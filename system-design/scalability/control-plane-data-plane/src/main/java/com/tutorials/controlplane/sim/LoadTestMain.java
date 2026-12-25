package com.tutorials.controlplane.sim;

import com.tutorials.controlplane.examples.Tables;
import com.tutorials.controlplane.examples.World;
import com.tutorials.controlplane.settings.FileChecks;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Refused;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.settings.SigningKey;
import com.tutorials.controlplane.settings.TrustedKeys;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code make load-test}: the day of the simulation, the same on every machine, and then a short
 * run of the real system that checks answers and only prints its speed.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadTestMain {

    private LoadTestMain() {
    }

    /**
     * Entry point.
     *
     * @param args requests per phase of the real run, 2,000 if missing
     * @throws Exception if a part cannot be started, or if a check of the real run fails
     */
    public static void main(String[] args) throws Exception {
        System.out.println("(a) One simulated day (a model on a virtual clock)\n");
        Tables.of("day", DaySimulation.run()).forEach(System.out::println);
        System.out.println("\n(b) The real system on ports of this machine: 4 data servers, 8 clients\n");
        Path dir = Files.createTempDirectory("control-plane-load");
        try {
            System.out.println(fileSpeed(20));
            System.out.println(describe(HttpLoadRun.run(dir, 8, args.length > 0 ? Integer.parseInt(args[0])
                    : 2_000)));
        } finally {
            deleteAll(dir);
        }
    }

    /** Writes and checks a full file of the standard size some times, and takes the time of the last one. */
    private static String fileSpeed(int times) throws Refused {
        SigningKey key = SigningKey.generate();
        Layout layout = Layout.standard();
        FileChecks checks = new FileChecks(layout, new TrustedKeys(key.publicKey()), Group.REST);
        SettingsFile file = SettingsFile.write(layout, Group.REST, 1, 0, 0, World.shop(layout.customers()), key);
        double writeMs = 0;
        double checkMs = 0;
        for (int i = 0; i < times; i++) {
            long began = System.nanoTime();
            byte[] bytes = SettingsFile.write(layout, Group.REST, 2, 0, 0, file.settings(), key).bytes();
            long written = System.nanoTime();
            checks.check(bytes, file);
            writeMs = (written - began) / 1e6;
            checkMs = (System.nanoTime() - written) / 1e6;
        }
        return String.format(Locale.ROOT, "one file with %,d customers (not checked)             write %.0f ms, "
                + "all checks %.0f ms", layout.customers(), writeMs, checkMs);
    }

    /**
     * Describes the real run.
     *
     * @param r the result of {@link HttpLoadRun#run}
     * @return some lines for the terminal
     * @throws IllegalStateException if a check has failed
     */
    public static String describe(Map<String, Object> r) {
        if (!((List<?>) r.get("problems")).isEmpty()) {
            throw new IllegalStateException("the real run failed its checks: " + r.get("problems"));
        }
        double seconds = (Double) r.get("seconds");
        return String.format(Locale.ROOT, """
                requests answered                                    %,d
                wrongly refused, wrongly let in, from an old version 0, 0, 0
                orders whose server died in the middle (502)         %d
                restarts of data servers without a control plane     %d, half of them without an object store too
                settings version at the end                          %d
                speed on this machine (not checked)                  %.0f requests/s, p50 %.1f ms, p99 %.1f ms
                PASS""", r.get("requests"), r.get("orders_with_unknown_end"), r.get("restarts"),
                r.get("settings_version_at_the_end"), (Long) r.get("requests") / seconds, r.get("p50_ms"),
                r.get("p99_ms"));
    }

    private static void deleteAll(Path dir) throws IOException {
        try (var files = Files.walk(dir)) {
            for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }
}
