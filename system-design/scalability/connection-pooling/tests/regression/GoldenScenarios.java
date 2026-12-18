// Author: Animesh Kumar Dubey
package regression;

import com.tutorials.pool.examples.Scenarios;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The scenarios behind the golden files in {@code tests/regression/golden/}. They are the
 * worked examples of the README, defined once in
 * {@link com.tutorials.pool.examples.Scenarios} so that {@code make run-all} prints exactly
 * what the golden files hold. Everything runs on a virtual clock with fixed seeds.
 *
 * <p>The regression tests share one run of each scenario ({@link #cached}): the golden
 * comparison and the named bug regressions read the same data, so each scenario runs once.
 *
 * @author Animesh Kumar Dubey
 */
final class GoldenScenarios {

    private static final Map<String, Object> CACHE = new LinkedHashMap<>();

    private GoldenScenarios() {
    }

    /** @return scenario name to a function that runs it */
    static Map<String, Supplier<Object>> all() {
        return Scenarios.all();
    }

    /**
     * @param name scenario name
     * @return its data, computed on first use
     */
    static synchronized Map<?, ?> cached(String name) {
        return (Map<?, ?>) CACHE.computeIfAbsent(name, n -> all().get(n).get());
    }
}
