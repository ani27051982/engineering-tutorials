package regression;

import com.tutorials.ridesharing.loadtest.CitySimulation;
import java.util.List;

/**
 * The four standard simulation runs, computed once per test JVM: the golden file and the
 * load-test shape checks both read them, and one run of all four takes about 15 s.
 *
 * @author Animesh Kumar Dubey
 */
final class SimulationRuns {

    private static List<CitySimulation.Run> runs;

    private SimulationRuns() {
    }

    /** @return the runs of {@link CitySimulation#runAll()}, in the order of the configurations */
    static synchronized List<CitySimulation.Run> standard() {
        if (runs == null) {
            runs = CitySimulation.runAll();
        }
        return runs;
    }
}
