# Feature Flags

**Decide at run time, per user, whether a feature is on, and say why.**
Deploying code and releasing a feature become two separate steps: code ships
dark behind a flag, and the flag is opened to testers, a country or a
percentage of users without another deploy. `FeatureFlags.evaluate` returns
the value **and the reason**, so "why is this on for me?" is a log line
instead of a debugging session.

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

Module `designpatterns::microservices::featureflags`. `stable_bucket` comes
from the canary module.

| Item | Meaning |
|---|---|
| `FlagDefinition::new(name)` | Enabled, default false, empty lists and rules, rollout 0; set other fields with struct update syntax |
| `AttributeRule::new(attribute, equals, value)` | One attribute rule |
| `EvaluationContext::new(user).with_attribute(k, v)` | Who is asking; `EvaluationContext::default()` is anonymous |
| `FeatureFlags::new()` / `define(definition)` | `Err(FlagError::EmptyName / Duplicate / BadPercent)` for a bad definition |
| `kill(name)` / `enable(name)` / `set_rollout(name, percent)` | Change a flag; `Err(FlagError::UnknownFlag)` if missing |
| `evaluate(name, &context, default) -> Evaluation` | `Evaluation { value, reason }`; never fails |
| `is_enabled(name, &context, default) -> bool` | Just the value |
| `Reason` | `UnknownFlag`, `KillSwitch`, `Allowlist`, `Denylist`, `Rule`, `Rollout`, `Default` (`as_str()` gives the snake_case name) |

## Usage

```rust
use designpatterns::microservices::featureflags::{
    AttributeRule, EvaluationContext, FeatureFlags, FlagDefinition, Reason,
};

let mut flags = FeatureFlags::new();
flags
    .define(FlagDefinition {
        allowlist: vec!["qa-1".to_string()],
        rules: vec![AttributeRule::new("country", "DE", true)],
        rollout_percent: 10,
        ..FlagDefinition::new("new-checkout")
    })
    .unwrap();
let qa = EvaluationContext::new("qa-1");
assert_eq!(flags.evaluate("new-checkout", &qa, false).reason, Reason::Allowlist);
let german = EvaluationContext::new("u").with_attribute("country", "DE");
assert!(flags.evaluate("new-checkout", &german, false).value);
flags.kill("new-checkout").unwrap();
assert_eq!(flags.evaluate("new-checkout", &qa, true).reason, Reason::KillSwitch);
assert_eq!(flags.evaluate("missing", &qa, true).reason, Reason::UnknownFlag);
```

## Common mistakes

- Bucketing by user id alone, so every flag at 30 % hits the same unlucky 30 %.
- Bucketing anonymous users: they all share the bucket of `""` and flip together.
- Returning `Err` for an unknown flag, which breaks code deployed before its flag
  was created; return the caller's default instead.
- A kill switch that is checked after the allowlist, so testers can never be
  switched off in an emergency.
- Forgetting to delete flags after the rollout reaches 100 %.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_featureflags
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
