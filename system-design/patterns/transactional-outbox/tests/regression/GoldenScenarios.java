package regression;

import com.tutorials.outbox.examples.Examples;
import com.tutorials.outbox.loadtest.OutboxSimulation;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Deterministic scenarios behind the golden files in {@code tests/regression/golden/}: the
 * five worked examples ({@link Examples}) and the load simulation.
 *
 * <p>{@link GoldenFileGenerator} writes each scenario's output to
 * {@code golden/<name>.json} ({@code make golden}); {@link GoldenFilesTest} recomputes it
 * and compares. Everything runs on a virtual clock with fixed seeds.
 *
 * @author Animesh Kumar Dubey
 */
final class GoldenScenarios {

    private GoldenScenarios() {
    }

    static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> s = new LinkedHashMap<>(Examples.all());
        s.put("load_test", () -> OutboxSimulation.toGolden(OutboxSimulation.runAll()));
        return s;
    }
}
