package unit.microservices.featureflags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import microservices.featureflags.AttributeRule;
import microservices.featureflags.Evaluation;
import microservices.featureflags.EvaluationContext;
import microservices.featureflags.FeatureFlags;
import microservices.featureflags.FlagDefinition;
import microservices.featureflags.FlagException;
import microservices.featureflags.Reason;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for FeatureFlags.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FeatureFlagsTest {

    private final FeatureFlags flags = new FeatureFlags();

    FeatureFlagsTest() {
        flags.define(FlagDefinition.named("new-checkout").withAllowlist("qa").withDenylist("vip")
                .withRules(new AttributeRule("country", "DE", true), new AttributeRule("plan", "free", false)));
    }

    private Evaluation ev(String user, Map<String, String> attributes, boolean defaultValue) {
        return flags.evaluate("new-checkout", new EvaluationContext(user, attributes), defaultValue);
    }

    @Test
    void allowlistAndDenylist() {
        assertEquals(new Evaluation(true, Reason.ALLOWLIST), ev("qa", Map.of(), false));
        assertEquals(new Evaluation(false, Reason.DENYLIST), ev("vip", Map.of("country", "DE"), false));
    }

    @Test
    void firstMatchingRuleWins() {
        assertEquals(new Evaluation(true, Reason.RULE), ev("u", Map.of("country", "DE", "plan", "free"), false));
        assertEquals(new Evaluation(false, Reason.RULE), ev("u", Map.of("plan", "free"), false));
        assertEquals(new Evaluation(false, Reason.DEFAULT), ev("u", Map.of("country", "de"), false));
    }

    @Test
    void killSwitchOverridesEverything() {
        flags.kill("new-checkout");
        assertEquals(new Evaluation(false, Reason.KILL_SWITCH), ev("qa", Map.of(), true));
        flags.enable("new-checkout");
        assertTrue(ev("qa", Map.of(), false).value());
    }

    @Test
    void rolloutOf100And0() {
        flags.setRollout("new-checkout", 100);
        assertEquals(new Evaluation(true, Reason.ROLLOUT), ev("someone", Map.of(), false));
        assertEquals(new Evaluation(false, Reason.DEFAULT), ev("", Map.of(), false));
        flags.setRollout("new-checkout", 0);
        assertEquals(Reason.DEFAULT, ev("someone", Map.of(), false).reason());
    }

    @Test
    void rolloutIsStablePerUser() {
        FeatureFlags store = new FeatureFlags();
        store.define(FlagDefinition.named("f").withRolloutPercent(50));
        List<Boolean> first = IntStream.range(0, 100).mapToObj(i -> store.isEnabled("f", EvaluationContext.of("u" + i))).toList();
        List<Boolean> again = IntStream.range(0, 100).mapToObj(i -> store.isEnabled("f", EvaluationContext.of("u" + i))).toList();
        assertEquals(first, again);
        long on = first.stream().filter(b -> b).count();
        assertTrue(on > 20 && on < 80);
    }

    @Test
    void defaultValueAndUnknownFlag() {
        flags.define(FlagDefinition.named("on-by-default").withDefaultValue(true));
        assertEquals(new Evaluation(true, Reason.DEFAULT), flags.evaluate("on-by-default", EvaluationContext.of("u"), false));
        assertEquals(new Evaluation(true, Reason.UNKNOWN_FLAG), flags.evaluate("ghost", EvaluationContext.of("u"), true));
        assertFalse(flags.isEnabled("ghost", EvaluationContext.of("u")));
    }

    @Test
    void invalidDefinitions() {
        assertThrows(FlagException.class, () -> flags.define(FlagDefinition.named("")));
        assertThrows(FlagException.class, () -> flags.define(FlagDefinition.named("x").withRolloutPercent(-1)));
        assertThrows(FlagException.class, () -> flags.define(FlagDefinition.named("x").withRolloutPercent(101)));
        assertThrows(FlagException.class, () -> flags.define(FlagDefinition.named("new-checkout")));
    }

    @Test
    void operationsOnUnknownFlags() {
        assertThrows(FlagException.class, () -> flags.kill("x"));
        assertThrows(FlagException.class, () -> flags.enable("x"));
        assertThrows(FlagException.class, () -> flags.setRollout("x", 5));
        assertThrows(FlagException.class, () -> flags.setRollout("new-checkout", 200));
    }
}
