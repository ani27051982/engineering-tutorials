package regression;

import com.tutorials.architectures.examples.Examples;
import com.tutorials.architectures.sim.SimResult;
import com.tutorials.architectures.sim.Simulation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Deterministic scenarios behind the golden files in {@code tests/regression/golden/}: the
 * six worked examples ({@link Examples}) and the load simulation.
 *
 * <p>{@link GoldenFileGenerator} writes each scenario's output to
 * {@code golden/<name>.json} ({@code make golden}); {@link GoldenFilesTest} recomputes it
 * and compares. Everything runs on a virtual clock or in-process with fixed seeds.
 *
 * @author Animesh Kumar Dubey
 */
final class GoldenScenarios {

    private static List<SimResult> simulation;

    private GoldenScenarios() {
    }

    /** @return the six simulation runs, computed once per test JVM (about 10 s) */
    static synchronized List<SimResult> simulation() {
        if (simulation == null) {
            simulation = Simulation.all();
        }
        return simulation;
    }

    static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> s = new LinkedHashMap<>(Examples.all());
        s.put("load_test", () -> Simulation.toGolden(simulation()));
        return s;
    }
}
