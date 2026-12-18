// Author: Animesh Kumar Dubey
package regression;

import com.tutorials.tickets.examples.Scenarios;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The scenarios behind the golden files in {@code tests/regression/golden/}. They are the
 * worked examples of the README, defined once in
 * {@link com.tutorials.tickets.examples.Scenarios} so that {@code make run-all} prints
 * exactly what the golden files hold. Everything runs on a virtual clock with fixed seeds.
 *
 * @author Animesh Kumar Dubey
 */
final class GoldenScenarios {

    private GoldenScenarios() {
    }

    /** @return scenario name to a function that runs it */
    static Map<String, Supplier<Object>> all() {
        return Scenarios.all();
    }
}
