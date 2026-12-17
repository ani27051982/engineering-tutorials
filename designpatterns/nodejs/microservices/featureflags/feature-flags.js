/**
 * Feature flags: decide per user, at run time, whether a feature is on.
 *
 * Shipping code and releasing a feature become two separate steps: the code
 * is deployed dark behind a flag, and the flag is opened to testers, a
 * country or a percentage of users without another deploy. Evaluation
 * follows one fixed order, and the first rule that applies decides:
 *
 * 1. unknown flag          -> the caller's default   (reason `unknown_flag`)
 * 2. kill switch (off)     -> false                  (`kill_switch`)
 * 3. user on the allowlist -> true                   (`allowlist`)
 * 4. user on the denylist  -> false                  (`denylist`)
 * 5. first attribute rule that matches -> its value  (`rule`)
 * 6. percentage rollout    -> true                   (`rollout`)
 * 7. the flag's default value                        (`default`)
 *
 * Returning the *reason* with the value makes "why is this on for me?" a log
 * line instead of a debugging session. The rollout buckets
 * `"<flag>:<user>"` with the same FNV-1a hash as the canary lesson, so two
 * flags at 30 % pick different users while each user stays put. Behaviour
 * matches `fixtures/regression/featureflags.json`.
 *
 * @module microservices/featureflags/feature-flags
 *
 * @author Animesh Kumar Dubey
 */

import { stableBucket } from '../canary/stable-hash.js';

/** Why an evaluation returned its value (values match the fixtures). */
export const Reason = Object.freeze({
  KILL_SWITCH: 'kill_switch',
  ALLOWLIST: 'allowlist',
  DENYLIST: 'denylist',
  RULE: 'rule',
  ROLLOUT: 'rollout',
  DEFAULT: 'default',
  UNKNOWN_FLAG: 'unknown_flag',
});

/** An invalid definition or an operation on a flag that does not exist. */
export class FlagError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'FlagError';
  }
}

/** Serves `value` when the context attribute `attribute` equals `equals` exactly. Immutable. */
export class AttributeRule {
  /**
   * @param {string} attribute e.g. "country"
   * @param {string} equals compared case-sensitively
   * @param {boolean} value served when the rule matches
   */
  constructor(attribute, equals, value) {
    this.attribute = attribute;
    this.equals = equals;
    this.value = value;
    Object.freeze(this);
  }
}

/** Everything that decides a flag; `enabled: false` is the kill switch. Immutable. */
export class FlagDefinition {
  /**
   * @param {object} options
   * @param {string} options.name
   * @param {boolean} [options.enabled]
   * @param {boolean} [options.defaultValue] served when no rule decides
   * @param {string[]} [options.allowlist] user ids that always get true
   * @param {string[]} [options.denylist] user ids that get false (unless allowlisted)
   * @param {AttributeRule[]} [options.rules] checked in order
   * @param {number} [options.rolloutPercent] 0..100
   */
  constructor({
    name,
    enabled = true,
    defaultValue = false,
    allowlist = [],
    denylist = [],
    rules = [],
    rolloutPercent = 0,
  }) {
    this.name = name;
    this.enabled = enabled;
    this.defaultValue = defaultValue;
    // Copies, frozen: a caller editing its array later must not change a live flag.
    this.allowlist = Object.freeze([...allowlist]);
    this.denylist = Object.freeze([...denylist]);
    this.rules = Object.freeze([...rules]);
    this.rolloutPercent = rolloutPercent;
    Object.freeze(this);
  }

  /**
   * @param {object} changes fields to replace
   * @returns {FlagDefinition} a copy with `changes` applied
   */
  with(changes) {
    return new FlagDefinition({ ...this, ...changes });
  }
}

/** Who is asking: a user id ("" = anonymous) and attributes such as country. Immutable. */
export class EvaluationContext {
  /**
   * @param {string} [userId]
   * @param {Record<string, string>} [attributes]
   */
  constructor(userId = '', attributes = {}) {
    this.userId = userId;
    this.attributes = Object.freeze({ ...attributes });
    Object.freeze(this);
  }
}

/** The decided value and the rule that decided it. Immutable. */
export class Evaluation {
  /**
   * @param {boolean} value
   * @param {string} reason a {@link Reason} value
   */
  constructor(value, reason) {
    this.value = value;
    this.reason = reason;
    Object.freeze(this);
  }
}

/**
 * @param {number} percent
 * @throws {FlagError} unless an integer in 0..100
 */
function checkPercent(percent) {
  if (!Number.isInteger(percent) || percent < 0 || percent > 100) {
    throw new FlagError(`rollout percent must be an integer in 0..100, got ${percent}`);
  }
}

/** An in-memory flag store. */
export class FeatureFlags {
  /** @type {Map<string, FlagDefinition>} */
  #flags = new Map();

  /**
   * Adds a flag.
   * @param {FlagDefinition} definition
   * @throws {FlagError} for an empty or duplicate name or a bad percentage
   */
  define(definition) {
    if (!definition.name) throw new FlagError('flag name must not be empty');
    if (this.#flags.has(definition.name)) throw new FlagError(`flag ${JSON.stringify(definition.name)} already exists`);
    checkPercent(definition.rolloutPercent);
    this.#flags.set(definition.name, definition);
  }

  #get(name) {
    const flag = this.#flags.get(name);
    if (!flag) throw new FlagError(`unknown flag ${JSON.stringify(name)}`);
    return flag;
  }

  /**
   * Turns the flag off for everybody, whatever the other rules say.
   * @param {string} name
   * @throws {FlagError} for an unknown flag
   */
  kill(name) {
    this.#flags.set(name, this.#get(name).with({ enabled: false }));
  }

  /**
   * Undoes {@link FeatureFlags#kill}.
   * @param {string} name
   * @throws {FlagError} for an unknown flag
   */
  enable(name) {
    this.#flags.set(name, this.#get(name).with({ enabled: true }));
  }

  /**
   * Changes the rollout percentage.
   * @param {string} name
   * @param {number} percent 0..100
   * @throws {FlagError} for an unknown flag or a bad percentage
   */
  setRollout(name, percent) {
    const flag = this.#get(name);
    checkPercent(percent);
    this.#flags.set(name, flag.with({ rolloutPercent: percent }));
  }

  /**
   * Decides a flag for a context. Never throws.
   * @param {string} name
   * @param {EvaluationContext} context
   * @param {boolean} defaultValue the caller's default, used for an unknown flag
   * @returns {Evaluation}
   */
  evaluate(name, context, defaultValue) {
    const flag = this.#flags.get(name);
    if (!flag) {
      // Code may ship before its flag is created (or after it is deleted):
      // the caller's default keeps it working.
      return new Evaluation(defaultValue, Reason.UNKNOWN_FLAG);
    }
    if (!flag.enabled) return new Evaluation(false, Reason.KILL_SWITCH);
    const user = context.userId;
    // An anonymous user has no identity to list or to bucket.
    if (user && flag.allowlist.includes(user)) return new Evaluation(true, Reason.ALLOWLIST);
    if (user && flag.denylist.includes(user)) return new Evaluation(false, Reason.DENYLIST);
    for (const rule of flag.rules) {
      // A missing attribute never matches; only the context's own keys count.
      if (Object.hasOwn(context.attributes, rule.attribute) && context.attributes[rule.attribute] === rule.equals) {
        return new Evaluation(rule.value, Reason.RULE);
      }
    }
    if (user && stableBucket(`${flag.name}:${user}`) < flag.rolloutPercent) {
      return new Evaluation(true, Reason.ROLLOUT);
    }
    return new Evaluation(flag.defaultValue, Reason.DEFAULT);
  }

  /**
   * Just the value of {@link FeatureFlags#evaluate}.
   * @param {string} name
   * @param {EvaluationContext} context
   * @param {boolean} [defaultValue]
   * @returns {boolean}
   */
  isEnabled(name, context, defaultValue = false) {
    return this.evaluate(name, context, defaultValue).value;
  }
}

/**
 * Runnable demo: one `new-checkout` flag evaluated for different users, in
 * rule order: allowlist, denylist, attribute rule, percentage rollout and
 * default, each answer printed with its reason. Then the rollout is raised
 * (the same 100 users only ever switch from off to on), the kill switch
 * turns it off for everyone, an unknown flag falls back to the caller's
 * default, and invalid definitions are rejected.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/featureflags/feature-flags.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Feature Flags: rule order, rollout, kill switch ==');
  const flags = new FeatureFlags();
  flags.define(
    new FlagDefinition({
      name: 'new-checkout',
      allowlist: ['qa-1'],
      denylist: ['vip-7'],
      rules: [new AttributeRule('country', 'DE', true), new AttributeRule('plan', 'legacy', false)],
      rolloutPercent: 10,
    }),
  );
  const ask = (label, context, defaultValue = false) => {
    const { value, reason } = flags.evaluate('new-checkout', context, defaultValue);
    console.log(`${label} -> ${value} (${reason})`);
  };
  ask("qa-1 (allowlisted)", new EvaluationContext('qa-1'));
  // The denylist is checked before rules, so a German VIP is still excluded.
  ask("vip-7 in DE (denylisted)", new EvaluationContext('vip-7', { country: 'DE' }));
  ask("u-1 in DE (rule)", new EvaluationContext('u-1', { country: 'DE' }));
  ask("u-2 on plan legacy (rule)", new EvaluationContext('u-2', { plan: 'legacy' }));
  ask("anonymous user", new EvaluationContext());
  const users = Array.from({ length: 100 }, (_, i) => new EvaluationContext(`user-${i}`));
  const onAt = () => new Set(users.filter((c) => flags.isEnabled('new-checkout', c)).map((c) => c.userId));
  const at10 = onAt();
  console.log(`rollout 10 % -> ${at10.size}/100 users on (reason for one of them: ${flags.evaluate('new-checkout', users.find((c) => at10.has(c.userId)), false).reason})`);
  flags.setRollout('new-checkout', 50);
  const at50 = onAt();
  // Stable buckets: raising the percentage only adds users, it never removes one.
  console.log(`setRollout 50 % -> ${at50.size}/100 users on; everyone from 10 % still on: ${[...at10].every((u) => at50.has(u))}`);
  flags.kill('new-checkout');
  ask('after kill(), qa-1', new EvaluationContext('qa-1'), true);
  flags.enable('new-checkout');
  ask('after enable(), qa-1', new EvaluationContext('qa-1'));
  const missing = flags.evaluate('dark-mode', new EvaluationContext('u-1'), true);
  console.log(`evaluate('dark-mode') (never defined) -> ${missing.value} (${missing.reason})`);
  const attempts = [
    ['define new-checkout again', () => flags.define(new FlagDefinition({ name: 'new-checkout' }))],
    ['setRollout 150', () => flags.setRollout('new-checkout', 150)],
    ["kill('dark-mode')", () => flags.kill('dark-mode')],
  ];
  for (const [label, attempt] of attempts) {
    try {
      attempt();
    } catch (err) {
      console.log(`${label} -> error: ${err.name}: ${err.message}`);
    }
  }
}

if (process.argv[1] === import.meta.filename) main();
