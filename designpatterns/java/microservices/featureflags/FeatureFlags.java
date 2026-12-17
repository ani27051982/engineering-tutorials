package microservices.featureflags;

import java.util.HashMap;
import java.util.Map;
import microservices.canary.StableHash;

/**
 * Decides per user, at run time, whether a feature is on: the Feature Flags pattern.
 *
 * <p>Evaluation follows one fixed order and the first rule that applies decides:
 * <ol>
 *   <li>unknown flag: the caller's default ({@link Reason#UNKNOWN_FLAG})</li>
 *   <li>kill switch: false ({@link Reason#KILL_SWITCH})</li>
 *   <li>allowlist: true; then denylist: false</li>
 *   <li>the first matching attribute rule: its value ({@link Reason#RULE})</li>
 *   <li>rollout: true when {@code stableBucket("<flag>:<user>") < rolloutPercent}</li>
 *   <li>the flag's default value ({@link Reason#DEFAULT})</li>
 * </ol>
 * The bucket hashes the flag name too, so two flags at 30 % pick different users. An anonymous
 * user (empty id) never matches a list and is never in a rollout.
 *
 * <p>Thread safety: every method is {@code synchronized}.
 *
 * @author Animesh Kumar Dubey
 */
public final class FeatureFlags {

    private final Map<String, FlagDefinition> flags = new HashMap<>();

    /** An empty store. */
    public FeatureFlags() {
    }

    private static void checkPercent(int percent) {
        if (percent < 0 || percent > 100) {
            throw new FlagException("rollout percent must be in 0..100, got " + percent);
        }
    }

    /**
     * Adds a flag.
     *
     * @param definition the definition
     * @throws FlagException for an empty or duplicate name or a percentage outside 0..100
     */
    public synchronized void define(FlagDefinition definition) {
        if (definition.name() == null || definition.name().isEmpty()) {
            throw new FlagException("flag name must not be empty");
        }
        if (flags.containsKey(definition.name())) {
            throw new FlagException("flag " + definition.name() + " already exists");
        }
        checkPercent(definition.rolloutPercent());
        flags.put(definition.name(), definition);
    }

    private FlagDefinition get(String name) {
        FlagDefinition flag = flags.get(name);
        if (flag == null) {
            throw new FlagException("unknown flag " + name);
        }
        return flag;
    }

    /**
     * Turns the flag off for everybody, whatever the other rules say.
     *
     * @param name the flag
     * @throws FlagException for an unknown flag
     */
    public synchronized void kill(String name) {
        flags.put(name, get(name).withEnabled(false));
    }

    /**
     * Undoes {@link #kill}.
     *
     * @param name the flag
     * @throws FlagException for an unknown flag
     */
    public synchronized void enable(String name) {
        flags.put(name, get(name).withEnabled(true));
    }

    /**
     * Changes the rollout percentage.
     *
     * @param name the flag
     * @param percent 0..100
     * @throws FlagException for an unknown flag or a percentage out of range
     */
    public synchronized void setRollout(String name, int percent) {
        FlagDefinition flag = get(name);
        checkPercent(percent);
        flags.put(name, flag.withRolloutPercent(percent));
    }

    /**
     * Decides a flag for a context. Never throws.
     *
     * @param name the flag
     * @param context who is asking
     * @param defaultValue returned for an unknown flag
     * @return the value and the reason
     */
    public synchronized Evaluation evaluate(String name, EvaluationContext context, boolean defaultValue) {
        FlagDefinition flag = flags.get(name);
        if (flag == null) {
            // Code may ship before its flag exists; the caller's default keeps it working.
            return new Evaluation(defaultValue, Reason.UNKNOWN_FLAG);
        }
        if (!flag.enabled()) {
            return new Evaluation(false, Reason.KILL_SWITCH);
        }
        String user = context.userId();
        boolean known = user != null && !user.isEmpty(); // anonymous users are never listed or bucketed
        if (known && flag.allowlist().contains(user)) {
            return new Evaluation(true, Reason.ALLOWLIST);
        }
        if (known && flag.denylist().contains(user)) {
            return new Evaluation(false, Reason.DENYLIST);
        }
        for (AttributeRule rule : flag.rules()) {
            if (rule.equals().equals(context.attributes().get(rule.attribute()))) {
                return new Evaluation(rule.value(), Reason.RULE);
            }
        }
        if (known && StableHash.stableBucket(flag.name() + ":" + user) < flag.rolloutPercent()) {
            return new Evaluation(true, Reason.ROLLOUT);
        }
        return new Evaluation(flag.defaultValue(), Reason.DEFAULT);
    }

    /**
     * Just the value of {@link #evaluate}, with false for unknown flags.
     *
     * @param name the flag
     * @param context who is asking
     * @return whether the feature is on
     */
    public boolean isEnabled(String name, EvaluationContext context) {
        return evaluate(name, context, false).value();
    }

    /**
     * Runnable demo of the Feature Flags lesson: one flag evaluated for different users shows the
     * fixed rule order (kill switch, allowlist, denylist, attribute rules, percentage rollout,
     * default) and the reason for every answer. The rollout is sticky per user (stable hash),
     * the kill switch overrides everything, and an unknown flag falls back to the caller's default.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=microservices.featureflags.FeatureFlags}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Feature Flags ==");
        FeatureFlags flags = new FeatureFlags();
        flags.define(FlagDefinition.named("new-checkout").withAllowlist("qa-1").withDenylist("bot-7")
                .withRules(new AttributeRule("country", "DE", true)).withRolloutPercent(10));
        System.out.println("define new-checkout: allowlist qa-1, denylist bot-7, rule country=DE, rollout 10 %");
        show(flags, "qa-1", EvaluationContext.of("qa-1"));
        show(flags, "bot-7 (country DE)", new EvaluationContext("bot-7", Map.of("country", "DE")));
        show(flags, "u-de (country DE)", new EvaluationContext("u-de", Map.of("country", "DE")));
        int on = 0;
        for (int u = 0; u < 1000; u++) {
            on += flags.isEnabled("new-checkout", EvaluationContext.of("user-" + u)) ? 1 : 0;
        }
        System.out.println("1000 other users at 10 % rollout -> " + on + " enabled");
        show(flags, "user-1", EvaluationContext.of("user-1"));
        flags.setRollout("new-checkout", 100);
        show(flags, "user-1 at 100 %", EvaluationContext.of("user-1"));
        // Emergency off: one switch beats allowlists, rules and rollout.
        flags.kill("new-checkout");
        show(flags, "qa-1 after kill", EvaluationContext.of("qa-1"));
        System.out.println("evaluate(missing, default true) -> " + flags.evaluate("missing", EvaluationContext.of("u"), true));
        try {
            flags.setRollout("new-checkout", 120);
        } catch (FlagException e) {
            System.out.println("setRollout(120) -> error: " + e.getMessage());
        }
    }

    private static void show(FeatureFlags flags, String label, EvaluationContext context) {
        Evaluation e = flags.evaluate("new-checkout", context, false);
        System.out.println("evaluate(new-checkout, " + label + ") -> " + e.value() + " (" + e.reason().label() + ")");
    }
}
