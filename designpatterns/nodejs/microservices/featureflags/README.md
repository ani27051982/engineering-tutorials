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
| 6 | `stableBucket("<flag>:<user>") < rolloutPercent` | true | `rollout` |
| 7 | otherwise | the flag's default value | `default` |

- Attribute rules compare exact, case-sensitive strings (`country` equals
  `DE`) in definition order.
- The rollout bucket uses the canary lesson's FNV-1a `stableBucket` over
  `"<flag name>:<user id>"`, so each user keeps their answer while two flags
  at 30 % pick different users.
- An anonymous user (empty id) never matches a list and is never in a rollout.
- `define` rejects an empty or duplicate name and a percentage outside
  0..100; `kill`, `enable` and `setRollout` reject unknown flags.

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

Module `microservices/featureflags/feature-flags.js`; the bucket comes from
`microservices/canary/stable-hash.js`.

| Member | Meaning |
|---|---|
| `new FlagDefinition({name, enabled = true, defaultValue = false, allowlist = [], denylist = [], rules = [], rolloutPercent = 0})` | Frozen definition (lists are copied) |
| `new AttributeRule(attribute, equals, value)` | One attribute rule |
| `new EvaluationContext(userId = '', attributes = {})` | Who is asking |
| `Evaluation {value, reason}` | `reason` is a `Reason` string |
| `define(definition)` | Throws `FlagError` for a bad or duplicate definition |
| `kill(name)`, `enable(name)`, `setRollout(name, percent)` | Change a flag at run time |
| `evaluate(name, context, defaultValue)` | Never throws |
| `isEnabled(name, context, defaultValue = false)` | Just the value |

## Usage

```js
import {
  AttributeRule, EvaluationContext, FeatureFlags, FlagDefinition, Reason,
} from './microservices/featureflags/feature-flags.js';

const flags = new FeatureFlags();
flags.define(new FlagDefinition({
  name: 'new-checkout',
  allowlist: ['qa-1'],
  rules: [new AttributeRule('country', 'DE', true)],
  rolloutPercent: 10,
}));
flags.evaluate('new-checkout', new EvaluationContext('qa-1'), false).reason;            // Reason.ALLOWLIST
flags.evaluate('new-checkout', new EvaluationContext('u', { country: 'DE' }), false).value; // true
flags.kill('new-checkout');                     // emergency: off for everybody
flags.evaluate('new-checkout', new EvaluationContext('qa-1'), true).reason;            // Reason.KILL_SWITCH
flags.evaluate('missing', new EvaluationContext('u'), true).reason;                    // Reason.UNKNOWN_FLAG
```

## Common mistakes

- Bucketing by user id alone, so every flag at 30 % hits the same unlucky 30 %.
- Bucketing anonymous users: they all share the bucket of `""` and flip together.
- Raising on an unknown flag, which breaks code deployed before its flag
  was created; return the caller's default instead.
- A kill switch that is checked after the allowlist, so testers can never be
  switched off in an emergency.
- Forgetting to delete flags after the rollout reaches 100 %.

## How to run

`feature-flags.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/featureflags/feature-flags.js
```
