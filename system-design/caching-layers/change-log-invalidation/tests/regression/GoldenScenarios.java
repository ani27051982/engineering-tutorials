package regression;

import com.tutorials.changelog.examples.Examples;
import com.tutorials.changelog.sim.SimResult;
import com.tutorials.changelog.sim.Simulation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * What the golden files hold: the five worked examples and the load simulation.
 *
 * @author Animesh Kumar Dubey
 */
final class GoldenScenarios {

    /** One run of the simulation, shared by all tests that look at it. */
    static final List<SimResult> SIMULATION = Simulation.runAll();

    private GoldenScenarios() {
    }

    static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> all = new LinkedHashMap<>(Examples.all());
        all.put("load_test", () -> Simulation.toMap(SIMULATION));
        return all;
    }
}
