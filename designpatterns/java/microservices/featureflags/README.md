# Feature Flags

**Decide at run time, per user, whether a feature is on, and say why.**
Deploying code and releasing a feature become two separate steps: code ships
dark behind a flag, and the flag is opened to testers, a country or a
percentage of users without another deploy. `FeatureFlags.evaluate` returns
the value **and the reason**, so "why is this on for me?" is a log line
instead of a debugging session.

## How to run

`FeatureFlags.java` has a `main` that runs this lesson on a small example and prints one line per step: one flag evaluated for different users shows the fixed rule order (kill switch, allowlist, denylist, attribute rules, percentage rollout, default) and the reason for every answer. The rollout is sticky per user (stable hash), the kill switch overrides everything, and an unknown flag falls back to the caller's default.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.featureflags.FeatureFlags
# or without make:
mvn -q compile && java -cp target/classes microservices.featureflags.FeatureFlags
```

## How it works

Evaluation follows one fixed order; the first rule that applies decides.

| Step | Condition | Value | Reason |
|---|---|---|---|
| 1 | the flag is not defined | the caller's default | `unknown_flag` |
| 2 | the flag is killed (`enabled` false) | false | `kill_switch` |
| 3 | the user is on the allowlist | true | `allowlist` |
| 4 | the user is on the denylist | false | `denylist` |
| 5 | the first attribute rule whose attribute equals its value | the rule's value | `rule` |
| 6 | `stable_bucket("<flag>:<user>") < rollout_percent` | true | `rollout` |
| 7 | otherwise | the flag's default value | `default` |

- Attribute rules compare exact, case-sensitive strings (`country` equals
  `DE`) in definition order.
- The rollout bucket uses the canary lesson's FNV-1a `stable_bucket` over
  `"<flag name>:<user id>"`, so each user keeps their answer while two flags
  at 30 % pick different users.
- An anonymous user (empty id) never matches a list and is never in a rollout.
- `define` rejects an empty or duplicate name and a percentage outside
  0..100; `kill`, `enable` and `set_rollout` reject unknown flags.

The behaviour is pinned by `designpatterns/fixtures/regression/featureflags.json`.

## When to use it

- Trunk-based development: unfinished features are merged and deployed dark.
- Progressive delivery: testers first, then one country, then a percentage.
- Operations: a kill switch that turns a misbehaving feature off in seconds.

## Trade-offs

- Pro: release decisions move from deploys to configuration, and are reversible.
- Pro: the reason makes every decision explainable and testable.
- Con: every flag doubles the code paths to test; old flags become debt and
  must be removed once a feature is fully on.
- Con: flag configuration is production configuration: it needs review,
  audit and a safe default when the flag service is unreachable.
- Con: rule order is a contract; changing it silently changes who sees what.

## Public API

Package `microservices.featureflags`; the bucket comes from
`microservices.canary.StableHash`.

| Type / member | Meaning |
|---|---|
| `record FlagDefinition(name, enabled, defaultValue, allowlist, denylist, rules, rolloutPercent)` | `FlagDefinition.named(name)` plus `withAllowlist`, `withDenylist`, `withRules`, `withRolloutPercent`, `withDefaultValue`, `withEnabled` |
| `record AttributeRule(String attribute, String equals, boolean value)` | One attribute rule |
| `record EvaluationContext(String userId, Map<String, String> attributes)` | `EvaluationContext.of(userId)` for no attributes |
| `record Evaluation(boolean value, Reason reason)` | `Reason.label()` gives `"kill_switch"`, ... |
| `void define(FlagDefinition)` | Throws `FlagException` (an `IllegalArgumentException`) |
| `kill(name)`, `enable(name)`, `setRollout(name, percent)` | Change a flag at run time |
| `Evaluation evaluate(name, context, defaultValue)` | Never throws |
| `boolean isEnabled(name, context)` | Just the value, false for unknown flags |

## Usage

```java
FeatureFlags flags = new FeatureFlags();
flags.define(FlagDefinition.named("new-checkout").withAllowlist("qa-1")
        .withRules(new AttributeRule("country", "DE", true)).withRolloutPercent(10));
flags.evaluate("new-checkout", EvaluationContext.of("qa-1"), false);          // (true, ALLOWLIST)
flags.evaluate("new-checkout", new EvaluationContext("u", Map.of("country", "DE")), false); // (true, RULE)
flags.kill("new-checkout");                                                    // emergency off
flags.evaluate("new-checkout", EvaluationContext.of("qa-1"), true);           // (false, KILL_SWITCH)
flags.evaluate("missing", EvaluationContext.of("u"), true);                   // (true, UNKNOWN_FLAG)
```

## Common mistakes

- Bucketing by user id alone, so every flag at 30 % hits the same unlucky 30 %.
- Bucketing anonymous users: they all share the bucket of `""` and flip together.
- Raising on an unknown flag, which breaks code deployed before its flag
  was created; return the caller's default instead.
- A kill switch that is checked after the allowlist, so testers can never be
  switched off in an emergency.
- Forgetting to delete flags after the rollout reaches 100 %.
