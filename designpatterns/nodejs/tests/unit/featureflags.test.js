// Unit tests: microservices/featureflags
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  AttributeRule,
  Evaluation,
  EvaluationContext,
  FeatureFlags,
  FlagDefinition,
  FlagError,
  Reason,
} from '../../microservices/featureflags/feature-flags.js';
import { stableBucket } from '../../microservices/canary/stable-hash.js';

function store() {
  const flags = new FeatureFlags();
  flags.define(
    new FlagDefinition({
      name: 'new-checkout',
      allowlist: ['qa-1'],
      denylist: ['vip-7'],
      rules: [new AttributeRule('country', 'DE', true), new AttributeRule('plan', 'free', false)],
      rolloutPercent: 0,
    }),
  );
  return flags;
}
const ctx = (user, attributes) => new EvaluationContext(user, attributes);

test('allowlist and denylist', () => {
  const flags = store();
  assert.deepEqual(flags.evaluate('new-checkout', ctx('qa-1'), false), new Evaluation(true, Reason.ALLOWLIST));
  assert.deepEqual(flags.evaluate('new-checkout', ctx('vip-7', { country: 'DE' }), true), new Evaluation(false, Reason.DENYLIST));
});

test('the first matching rule wins; matching is exact', () => {
  const flags = store();
  assert.deepEqual(flags.evaluate('new-checkout', ctx('u', { plan: 'free', country: 'DE' }), false), new Evaluation(true, Reason.RULE));
  assert.deepEqual(flags.evaluate('new-checkout', ctx('u', { plan: 'free' }), true), new Evaluation(false, Reason.RULE));
  assert.equal(flags.evaluate('new-checkout', ctx('u', { country: 'de' }), false).reason, Reason.DEFAULT);
});

test('the kill switch overrides everything and enable undoes it', () => {
  const flags = store();
  flags.kill('new-checkout');
  assert.deepEqual(flags.evaluate('new-checkout', ctx('qa-1'), true), new Evaluation(false, Reason.KILL_SWITCH));
  flags.enable('new-checkout');
  assert.equal(flags.isEnabled('new-checkout', ctx('qa-1')), true);
});

test('rollout of 100 and 0', () => {
  const flags = store();
  flags.setRollout('new-checkout', 100);
  assert.deepEqual(flags.evaluate('new-checkout', ctx('user-3'), false), new Evaluation(true, Reason.ROLLOUT));
  assert.equal(flags.evaluate('new-checkout', ctx(''), false).reason, Reason.DEFAULT, 'anonymous is never rolled out');
  flags.setRollout('new-checkout', 0);
  assert.equal(flags.evaluate('new-checkout', ctx('user-3'), false).reason, Reason.DEFAULT);
});

test('rollout follows the bucket of "<flag>:<user>"', () => {
  const flags = new FeatureFlags();
  flags.define(new FlagDefinition({ name: 'f', rolloutPercent: 40 }));
  for (let i = 0; i < 50; i += 1) {
    const user = `user-${i}`;
    assert.equal(flags.isEnabled('f', ctx(user)), stableBucket(`f:${user}`) < 40, user);
  }
});

test('the flag default and the caller default for unknown flags', () => {
  const flags = new FeatureFlags();
  flags.define(new FlagDefinition({ name: 'beta', defaultValue: true }));
  assert.deepEqual(flags.evaluate('beta', ctx('u'), false), new Evaluation(true, Reason.DEFAULT));
  assert.deepEqual(flags.evaluate('ghost', ctx('u'), true), new Evaluation(true, Reason.UNKNOWN_FLAG));
  assert.equal(flags.isEnabled('ghost', ctx('u')), false);
});

for (const [label, def] of [
  ['empty name', { name: '' }],
  ['percent above 100', { name: 'x', rolloutPercent: 101 }],
  ['negative percent', { name: 'x', rolloutPercent: -1 }],
]) {
  test(`invalid definition: ${label}`, () => {
    assert.throws(() => new FeatureFlags().define(new FlagDefinition(def)), FlagError);
  });
}

test('duplicate names and operations on unknown flags fail', () => {
  const flags = store();
  assert.throws(() => flags.define(new FlagDefinition({ name: 'new-checkout' })), /already exists/);
  assert.throws(() => flags.kill('nope'), FlagError);
  assert.throws(() => flags.enable('nope'), FlagError);
  assert.throws(() => flags.setRollout('nope', 5), FlagError);
  assert.throws(() => flags.setRollout('new-checkout', 150), FlagError);
});

test('definitions are immutable copies', () => {
  const allow = ['a'];
  const def = new FlagDefinition({ name: 'x', allowlist: allow });
  allow.push('b');
  assert.deepEqual([...def.allowlist], ['a']);
  assert.ok(Object.isFrozen(def));
});
