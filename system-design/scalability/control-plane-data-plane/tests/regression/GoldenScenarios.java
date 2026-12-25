package regression;

import com.tutorials.controlplane.examples.Examples;
import com.tutorials.controlplane.sim.DaySimulation;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * What the golden files hold: the worked examples, the capacity plan and the simulated day.
 *
 * @author Animesh Kumar Dubey
 */
final class GoldenScenarios {

    private static Map<String, Map<String, Object>> results;

    private GoldenScenarios() {
    }

    /**
     * One run of everything, shared by all tests that look at it. The scenarios have nothing in common, so they run
     * side by side. Not in a static field: other threads would wait for this class to be ready, and it for them.
     */
    static synchronized Map<String, Map<String, Object>> results() {
        if (results == null) {
            results = all().entrySet().parallelStream()
                    .collect(Collectors.toConcurrentMap(Map.Entry::getKey, e -> e.getValue().get()));
        }
        return results;
    }

    static Map<String, Supplier<Map<String, Object>>> all() {
        Map<String, Supplier<Map<String, Object>>> all = new LinkedHashMap<>(Examples.all());
        all.put("day", DaySimulation::run);
        return all;
    }
}
