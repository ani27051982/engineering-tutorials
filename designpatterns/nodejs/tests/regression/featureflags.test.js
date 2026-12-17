// Regression: fixtures/regression/featureflags.json (reasons, "flag:user" buckets and scripts)
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { fnv1a32, stableBucket } from '../../microservices/canary/stable-hash.js';
import {
  AttributeRule,
  EvaluationContext,
  FeatureFlags,
  FlagDefinition,
  FlagError,
  Reason,
} from '../../microservices/featureflags/feature-flags.js';

const fixture = loadFixture('featureflags');

/** Maps a snake_case JSON definition to a FlagDefinition. */
function definition(f) {
  return new FlagDefinition({
    name: f.name,
    enabled: f.enabled,
    defaultValue: f.default_value,
    allowlist: f.allowlist,
    denylist: f.denylist,
    rules: f.rules.map((r) => new AttributeRule(r.attribute, r.equals, r.value)),
    rolloutPercent: f.rollout_percent,
  });
}

test('feature flags: reasons', () => {
  assert.deepEqual(Object.values(Reason), fixture.reasons);
});

for (const b of fixture.buckets) {
  test(`feature flags: bucket of ${b.key}`, () => {
    assert.equal(b.key, `${b.flag}:${b.user}`);
    assert.equal(fnv1a32(b.key), b.fnv1a32);
    assert.equal(stableBucket(b.key), b.bucket);
  });
}

for (const c of fixture.cases) {
  test(`feature flags: ${c.name}`, () => {
    const flags = new FeatureFlags();
    for (const f of c.flags) flags.define(definition(f));
    const actual = [];
    for (const [op, ...args] of c.ops) {
      try {
        if (op === 'evaluate') {
          const [name, user, attributes, defaultValue] = args;
          const { value, reason } = flags.evaluate(name, new EvaluationContext(user, attributes), defaultValue);
          actual.push({ value, reason });
        } else if (op === 'kill' || op === 'enable') {
          flags[op](args[0]);
          actual.push(null);
        } else if (op === 'set_rollout') {
          flags.setRollout(args[0], args[1]);
          actual.push(null);
        } else if (op === 'define') {
          flags.define(definition(args[0]));
          actual.push(null);
        } else {
          throw new Error(`unknown op ${op}`);
        }
      } catch (err) {
        assert.ok(err instanceof FlagError, `${op}: ${err}`);
        actual.push(ERROR);
      }
    }
    assert.deepEqual(actual, c.expected);
  });
}
