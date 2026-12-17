package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java12.switchexpressions.SwitchExpressionsExample;
import com.tutorials.java12.switchexpressions.SwitchExpressionsExample.Day;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * PREVIEW (JEP 325) together with standard Java 12 APIs: a week planner that maps day numbers with
 * a switch expression, groups them with {@code Collectors.teeing} and formats the result with
 * {@code String.indent}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class CommandRouterPreviewIntegrationTest {

    /** Splits a week into work and weekend days in one pass and renders both lists. */
    @Test
    void weekPlan() {
        List<Day> week = Arrays.stream(new int[] {1, 2, 3, 4, 5, 6, 7})
                .mapToObj(SwitchExpressionsExample::dayOf)
                .collect(Collectors.toList());
        String plan = week.stream().collect(Collectors.teeing(
                Collectors.filtering(d -> !SwitchExpressionsExample.isWeekend(d), Collectors.counting()),
                Collectors.filtering(SwitchExpressionsExample::isWeekend,
                        Collectors.mapping(Day::name, Collectors.joining(", "))),
                (workDays, weekend) -> ("work days: " + workDays + "\nweekend: " + weekend).indent(2)));
        assertEquals("  work days: 5\n  weekend: SATURDAY, SUNDAY\n", plan);
    }

    /** Commands routed with the colon-style switch expression, totals summed. */
    @Test
    void commandCodes() {
        int sum = List.of("start", "stop", "run", "fly").stream().mapToInt(SwitchExpressionsExample::commandCode).sum();
        assertEquals(1 + 2 + 1 - 1, sum);
    }
}
