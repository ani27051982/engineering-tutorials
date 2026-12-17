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
| 2 | the flag is killed (`Enabled` false) | false | `kill_switch` |
| 3 | the user is on the allowlist | true | `allowlist` |
| 4 | the user is on the denylist | false | `denylist` |
| 5 | the first attribute rule whose attribute equals its value | the rule's value | `rule` |
| 6 | `StableBucket("<flag>:<user>") < RolloutPercent` | true | `rollout` |
| 7 | otherwise | the flag's default value | `default` |

- Attribute rules compare exact, case-sensitive strings (`country` equals
  `DE`) in definition order.
- The rollout bucket uses the canary lesson's FNV-1a `StableBucket` over
  `"<flag name>:<user id>"`, so each user keeps their answer while two flags
  at 30 % pick different users.
- An anonymous user (empty id) never matches a list and is never in a rollout.
- `Define` rejects an empty or duplicate name and a percentage outside
  0..100; `Kill`, `Enable` and `SetRollout` reject unknown flags.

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

Package `tutorials/designpatterns/microservices/featureflags`; the bucket
comes from `canary.StableBucket`. The store is safe for concurrent use.

Go's zero value of a `bool` is `false`, so a `FlagDefinition{Name: "x"}`
literal would define a *killed* flag. Use `NewFlagDefinition(name)` (enabled,
everything else at its default) or set `Enabled: true` yourself. A missing
attribute is not the same as an empty one: the rule loop checks the map's
`ok` result, because a missing key reads as `""`.

| Member | Meaning |
|---|---|
| `FlagDefinition{Name, Enabled, DefaultValue, Allowlist, Denylist, Rules, RolloutPercent}` | A plain value; `Define` copies the slices |
| `NewFlagDefinition(name)` | Enabled, default `false`, 0 % |
| `AttributeRule{Attribute, Equals, Value}` | One attribute rule |
| `EvaluationContext{UserID, Attributes}` | Who is asking |
| `Evaluation{Value, Reason}` | `Reason` is a string type: `ReasonKillSwitch`, ..., `ReasonUnknownFlag` |
| `New()`, `Define(def) error` | `ErrEmptyName`, `ErrDuplicate`, `ErrBadPercent` |
| `Kill(name)`, `Enable(name)`, `SetRollout(name, percent) error` | Change a flag at run time; `ErrUnknownFlag` |
| `Evaluate(name, ctx, defaultValue) Evaluation` | Never fails |
| `IsEnabled(name, ctx, defaultValue) bool` | Just the value |

## Usage

```go
flags := featureflags.New()
def := featureflags.NewFlagDefinition("new-checkout")
def.Allowlist = []string{"qa-1"}
def.Rules = []featureflags.AttributeRule{{Attribute: "country", Equals: "DE", Value: true}}
def.RolloutPercent = 10
flags.Define(def)

qa := featureflags.EvaluationContext{UserID: "qa-1"}
flags.Evaluate("new-checkout", qa, false).Reason // featureflags.ReasonAllowlist
flags.Evaluate("new-checkout", featureflags.EvaluationContext{UserID: "u",
	Attributes: map[string]string{"country": "DE"}}, false).Value // true
flags.Kill("new-checkout")                       // emergency: off for everybody
flags.Evaluate("new-checkout", qa, true).Reason  // featureflags.ReasonKillSwitch
flags.Evaluate("missing", qa, true).Reason       // featureflags.ReasonUnknownFlag
```

## Common mistakes

- Bucketing by user id alone, so every flag at 30 % hits the same unlucky 30 %.
- Bucketing anonymous users: they all share the bucket of `""` and flip together.
- Returning an error for an unknown flag, which breaks code deployed before its flag
  was created; return the caller's default instead.
- A kill switch that is checked after the allowlist, so testers can never be
  switched off in an emergency.
- Forgetting to delete flags after the rollout reaches 100 %.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/featureflags/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
