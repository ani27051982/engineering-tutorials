package microservices.featureflags;

import java.util.List;
import java.util.Set;

/**
 * Everything that decides one flag. Immutable; the {@code with...} methods return copies.
 *
 * @param name unique, non-empty name
 * @param enabled false is the kill switch
 * @param defaultValue value when no rule applies
 * @param allowlist users who always get true
 * @param denylist users who always get false (checked after the allowlist)
 * @param rules attribute rules, first match wins
 * @param rolloutPercent share of users (by stable bucket) who get true, 0..100
 *
 * @author Animesh Kumar Dubey
 */
public record FlagDefinition(String name, boolean enabled, boolean defaultValue, Set<String> allowlist,
                             Set<String> denylist, List<AttributeRule> rules, int rolloutPercent) {

    /**
     * Copies the collections.
     *
     * @param name unique, non-empty name
     * @param enabled false is the kill switch
     * @param defaultValue value when no rule applies
     * @param allowlist users who always get true
     * @param denylist users who always get false
     * @param rules attribute rules, first match wins
     * @param rolloutPercent share of users who get true
     */
    public FlagDefinition {
        allowlist = Set.copyOf(allowlist);
        denylist = Set.copyOf(denylist);
        rules = List.copyOf(rules);
    }

    /**
     * An enabled flag that is off for everybody until rules are added.
     *
     * @param name the flag name
     * @return the definition
     */
    public static FlagDefinition named(String name) {
        return new FlagDefinition(name, true, false, Set.of(), Set.of(), List.of(), 0);
    }

    /**
     * Copy with another kill-switch state.
     *
     * @param newEnabled false to kill the flag
     * @return the copy
     */
    public FlagDefinition withEnabled(boolean newEnabled) {
        return new FlagDefinition(name, newEnabled, defaultValue, allowlist, denylist, rules, rolloutPercent);
    }

    /**
     * Copy with another default value.
     *
     * @param newDefault value when no rule applies
     * @return the copy
     */
    public FlagDefinition withDefaultValue(boolean newDefault) {
        return new FlagDefinition(name, enabled, newDefault, allowlist, denylist, rules, rolloutPercent);
    }

    /**
     * Copy with another allowlist.
     *
     * @param users users who always get true
     * @return the copy
     */
    public FlagDefinition withAllowlist(String... users) {
        return new FlagDefinition(name, enabled, defaultValue, Set.of(users), denylist, rules, rolloutPercent);
    }

    /**
     * Copy with another denylist.
     *
     * @param users users who always get false
     * @return the copy
     */
    public FlagDefinition withDenylist(String... users) {
        return new FlagDefinition(name, enabled, defaultValue, allowlist, Set.of(users), rules, rolloutPercent);
    }

    /**
     * Copy with other attribute rules.
     *
     * @param newRules rules, first match wins
     * @return the copy
     */
    public FlagDefinition withRules(AttributeRule... newRules) {
        return new FlagDefinition(name, enabled, defaultValue, allowlist, denylist, List.of(newRules), rolloutPercent);
    }

    /**
     * Copy with another rollout percentage (validated by {@link FeatureFlags}).
     *
     * @param percent share of users who get true
     * @return the copy
     */
    public FlagDefinition withRolloutPercent(int percent) {
        return new FlagDefinition(name, enabled, defaultValue, allowlist, denylist, rules, percent);
    }
}
