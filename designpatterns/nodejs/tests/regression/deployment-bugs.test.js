// Named regressions for the deployment patterns (sidecar, strangler fig,
// blue/green, canary, feature flags). Each test name states the bug it
// guards against; read it before "fixing" a failing test.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Sidecar, SidecarConfig } from '../../microservices/sidecar/sidecar.js';
import { StranglerRouter } from '../../microservices/stranglerfig/strangler-router.js';
import { BlueGreenDeployment, DeploymentError } from '../../microservices/bluegreen/blue-green.js';
import { CanaryRelease, CanaryState, fnv1a32, stableBucket } from '../../microservices/canary/canary-release.js';
import { EvaluationContext, FeatureFlags, FlagDefinition, Reason } from '../../microservices/featureflags/feature-flags.js';

const ok = (body = 'ok') => () => ({ status: 200, body });

test('sidecar must not retry a POST (a retried write creates a second order)', async () => {
  const calls = [];
  const sidecar = new Sidecar((r) => (calls.push(r.method), { status: 503, body: 'busy' }), new SidecarConfig({ authToken: 't' }));
  await sidecar.handle({ method: 'POST', path: '/orders' });
  assert.deepEqual(calls, ['POST']);
});

test('sidecar counts a retried request once in metrics, not once per attempt', async () => {
  const statuses = [500, 200];
  const sidecar = new Sidecar(() => ({ status: statuses.shift(), body: '' }), new SidecarConfig({ authToken: 't' }));
  await sidecar.handle({ method: 'GET', path: '/orders' });
  assert.deepEqual(sidecar.metrics(), [{ route: 'GET /orders', count: 1, errors: 0 }]);
});

test('sidecar keeps a mixed-case client request id instead of adding a second one', async () => {
  const seen = [];
  const sidecar = new Sidecar((r) => (seen.push(r.headers), { status: 200, body: '' }));
  await sidecar.handle({ method: 'GET', path: '/', headers: { 'X-Request-Id': 'trace-1' } });
  assert.deepEqual(Object.keys(seen[0]).filter((k) => k.toLowerCase() === 'x-request-id'), ['x-request-id']);
  assert.equal(seen[0]['x-request-id'], 'trace-1');
});

test('sidecar must not let a crashing app reject the proxy call', async () => {
  const sidecar = new Sidecar(() => {
    throw new Error('kaboom');
  }, new SidecarConfig({ retryIdempotent: false }));
  const response = await sidecar.handle({ method: 'GET', path: '/' });
  assert.deepEqual([response.status, response.body], [502, 'app error: kaboom']);
});

test('strangler shadow must not duplicate writes on the modern service', async () => {
  const modernCalls = [];
  const router = new StranglerRouter(ok(), (r) => (modernCalls.push(r.method), { status: 200, body: 'ok' }));
  router.shadow('/orders');
  await router.handle({ method: 'POST', path: '/orders' });
  assert.deepEqual(modernCalls, []);
});

test('strangler prefix must not match inside a path segment (/orders vs /ordersx)', () => {
  const router = new StranglerRouter(ok(), ok());
  router.migrate('/orders');
  assert.equal(router.route('/ordersx'), 'legacy');
});

test('strangler shadow crash must not reach the user', async () => {
  const router = new StranglerRouter(ok('legacy'), async () => {
    throw new Error('modern down');
  });
  router.shadow('/search');
  assert.equal((await router.handle({ method: 'GET', path: '/search' })).body, 'legacy');
  assert.deepEqual(router.mismatches(), ['GET /search legacy=200:legacy modern=error']);
});

test('blue/green deploy after a switch must clear the rollback target', async () => {
  const bg = new BlueGreenDeployment('v1', ok('v1'));
  bg.deploy('v2', ok('v2'));
  await bg.switchOver();
  bg.deploy('v3-broken', () => ({ status: 500, body: 'v3' }));
  assert.throws(() => bg.rollback(), DeploymentError);
  assert.equal((await bg.handle({ path: '/' })).body, 'v2');
});

test('blue/green failed health check must not leave a switch in progress', async () => {
  const bg = new BlueGreenDeployment('v1', ok());
  bg.deploy('v2', () => ({ status: 503, body: 'starting' }));
  await assert.rejects(bg.beginSwitch(), DeploymentError);
  assert.equal(bg.isSwitching(), false);
  assert.equal(bg.deploy('v2.1', ok()), 'green');
});

test('blue/green deploy during an in-flight health check is refused', async () => {
  let release;
  const bg = new BlueGreenDeployment('v1', ok());
  bg.deploy('v2', () => new Promise((resolve) => (release = () => resolve({ status: 200, body: 'ok' }))));
  const switching = bg.beginSwitch();
  // The health check is still pending: replacing what it checks must fail.
  assert.throws(() => bg.deploy('v3', ok()), DeploymentError);
  release();
  assert.equal(await switching, 'green');
  assert.equal(bg.completeSwitch(), 'green');
  assert.equal(bg.versionOf('green'), 'v2');
});

test('canary error rate exactly at the threshold must not roll back (> not >=)', () => {
  const release = new CanaryRelease(ok(), ok(), 100, 10);
  release.promote();
  for (let i = 0; i < 10; i += 1) release.record('canary', i !== 0); // 1 in 10 = exactly 100 per mille
  assert.equal(release.state(), CanaryState.RUNNING);
});

test('canary hash uses UTF-8 bytes, not UTF-16 code units', () => {
  assert.equal(fnv1a32('zoë'), 1125401212);
  assert.equal(stableBucket('日本'), 21);
});

test('canary hash stays unsigned above 2^31 (no negative buckets)', () => {
  assert.equal(fnv1a32('user-1'), 4115888500);
  assert.equal(stableBucket('user-1'), 0);
});

test('canary stage metrics reset on promote so old failures do not roll back a fixed canary', () => {
  const release = new CanaryRelease(ok(), ok(), 500, 2);
  release.promote();
  release.record('canary', false);
  release.promote();
  release.record('canary', true);
  release.record('canary', true);
  assert.equal(release.state(), CanaryState.RUNNING);
  assert.equal(release.stageMetrics().errors, 0);
});

test('flags rollout bucket includes the flag name so two 30 % flags pick different users', () => {
  const flags = new FeatureFlags();
  flags.define(new FlagDefinition({ name: 'new-checkout', rolloutPercent: 30 }));
  flags.define(new FlagDefinition({ name: 'dark-mode', rolloutPercent: 30 }));
  const users = Array.from({ length: 12 }, (_, i) => `user-${i + 1}`);
  const a = users.map((u) => flags.isEnabled('new-checkout', new EvaluationContext(u)));
  const b = users.map((u) => flags.isEnabled('dark-mode', new EvaluationContext(u)));
  assert.notDeepEqual(a, b);
});

test('flags anonymous user is never in a rollout or a list', () => {
  const flags = new FeatureFlags();
  flags.define(new FlagDefinition({ name: 'search', allowlist: [''], rolloutPercent: 100 }));
  assert.equal(flags.evaluate('search', new EvaluationContext(''), true).reason, Reason.DEFAULT);
});

test('bug: completeSwitch() during the health check sent users to a version nobody had verified', async () => {
  const check = Promise.withResolvers();
  const v2 = ({ path }) => (path === '/health' ? check.promise : { status: 200, body: 'v2' });
  const bg = new BlueGreenDeployment('v1', () => ({ status: 200, body: 'v1' }));
  bg.deploy('v2', v2);
  const begin = bg.beginSwitch();
  assert.throws(() => bg.completeSwitch(), DeploymentError);
  assert.throws(() => bg.abortSwitch(), DeploymentError);
  assert.equal(bg.live(), 'blue');
  check.resolve({ status: 503, body: 'still migrating' });
  await assert.rejects(begin, /failed its health check/);
  assert.equal(bg.isSwitching(), false);
  assert.equal((await bg.handle({ method: 'GET', path: '/' })).body, 'v1');
});
