package microservices.featureflags;

import java.util.Locale;

/**
 * Why an evaluation returned its value, in rule order.
 *
 * @author Animesh Kumar Dubey
 */
public enum Reason {
    /** The flag is killed: off for everybody. */
    KILL_SWITCH,
    /** The user is on the allowlist. */
    ALLOWLIST,
    /** The user is on the denylist. */
    DENYLIST,
    /** An attribute rule matched. */
    RULE,
    /** The user's bucket is inside the rollout percentage. */
    ROLLOUT,
    /** No rule applied: the flag's own default value. */
    DEFAULT,
    /** The flag does not exist: the caller's default. */
    UNKNOWN_FLAG;

    /**
     * The lower-case name used in logs and the fixtures.
     *
     * @return for example {@code "kill_switch"}
     */
    public String label() {
        return name().toLowerCase(Locale.ROOT);
    }
}
