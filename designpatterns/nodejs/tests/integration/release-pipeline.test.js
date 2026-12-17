// Integration: one release of the orders service through all five deployment patterns.
//
// 1. Strangler fig: the monolith answers everything; /orders is first
//    shadowed (no mismatches), then migrated to the new orders service.
// 2. Sidecar: the new service is reached only through its sidecar, which adds
//    the token and request ids, retries GETs once and keeps metrics.
// 3. Blue/green: orders v1 runs on blue.
// 4. Feature flags: v2 ships "express shipping" dark behind a flag.
// 5. Canary: a broken v2.0 is rolled back automatically by its first error
//    (the sidecar's retry then lands on stable, so the user never sees it);
//    the fixed v2.1 is promoted 1 -> 5 -> 25 -> 50 -> 100 %.
// 6. Blue/green cut-over: v2.1 goes to green, the canary is retired, the flag
//    is opened, killed, and finally blue/green rolls back to v1.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { StranglerRouter, MODERN, LEGACY } from '../../microservices/stranglerfig/strangler-router.js';
import { Sidecar, SidecarConfig } from '../../microservices/sidecar/sidecar.js';
import { BlueGreenDeployment, GREEN } from '../../microservices/bluegreen/blue-green.js';
import { CANARY, CanaryRelease, CanaryState, STABLE } from '../../microservices/canary/canary-release.js';
import { EvaluationContext, FeatureFlags, FlagDefinition } from '../../microservices/featureflags/feature-flags.js';

const USER_HEADER = 'x-user-id';
const USERS = Array.from({ length: 40 }, (_, i) => `user-${i + 1}`);

const monolith = ({ path }) => ({ status: 200, body: `order page ${path}` });

/** A version of the new orders service; it knows nothing about tokens, retries or metrics. */
function ordersService(version, { flags = null, broken = false } = {}) {
  return (request) => {
    if (request.path === '/health') return { status: 200, body: 'ok' };
    assert.equal(request.headers.authorization, 'Bearer orders-token', 'added by the sidecar');
    if (broken) return { status: 500, body: `${version} crashed` };
    let body = `order page ${request.path}`;
    const user = request.headers[USER_HEADER] ?? '';
    if (flags?.isEnabled('express-shipping', new EvaluationContext(user))) body += ' +express';
    return { status: 200, body };
  };
}

const get = (router, user, path = '/orders/42') =>
  router.handle({ method: 'GET', path, headers: { [USER_HEADER]: user } });

test('release pipeline: strangle, sidecar, flag, canary with rollback, blue/green cut-over', async () => {
  const flags = new FeatureFlags();
  flags.define(new FlagDefinition({ name: 'express-shipping', allowlist: ['user-1'] }));
  const deployment = new BlueGreenDeployment('v1', ordersService('v1'));

  // What the sidecar fronts can be swapped (blue/green, then canary, then
  // blue/green again) without the sidecar or the router noticing.
  let entry = (request) => deployment.handle(request);
  const sidecar = new Sidecar((request) => entry(request), new SidecarConfig({ authToken: 'orders-token' }));
  const router = new StranglerRouter(monolith, (request) => sidecar.handle(request));
  let modernRequests = 0;

  // 1. Strangle /orders in: shadow first, then migrate.
  router.shadow('/orders');
  assert.equal((await get(router, 'user-5')).body, 'order page /orders/42');
  modernRequests += 1;
  assert.deepEqual(router.mismatches(), []);
  router.migrate('/orders');
  assert.equal(router.route('/orders/42'), MODERN);
  assert.equal(router.route('/users/1'), LEGACY);

  // 2. A broken v2.0 as a canary: the first canary error rolls it back.
  const broken = new CanaryRelease(
    (r) => deployment.handle(r),
    ordersService('v2.0', { flags, broken: true }),
    100,
  );
  entry = (request) => broken.serve(request.headers[USER_HEADER] ?? '', request);
  assert.equal(broken.promote(), 1);
  const canaryUser = USERS.find((u) => broken.route(u) === CANARY);
  const first = await get(router, canaryUser);
  modernRequests += 1;
  // The sidecar retried the GET; by then the canary had rolled itself back.
  assert.equal(first.status, 200);
  assert.equal(broken.state(), CanaryState.ROLLED_BACK);
  assert.deepEqual([broken.metrics(CANARY).errors, broken.metrics(STABLE).requests], [1, 1]);

  // 3. The fixed v2.1 goes through every stage with healthy traffic.
  const canary = new CanaryRelease((r) => deployment.handle(r), ordersService('v2.1', { flags }), 100, 5);
  entry = (request) => canary.serve(request.headers[USER_HEADER] ?? '', request);
  const seenExpress = new Set();
  while (canary.state() !== CanaryState.COMPLETE) {
    canary.promote();
    for (const user of USERS) {
      const response = await get(router, user);
      modernRequests += 1;
      assert.equal(response.status, 200);
      if (response.body.endsWith('+express')) seenExpress.add(user);
    }
  }
  assert.deepEqual([...seenExpress], ['user-1'], 'shipped dark: only the allowlisted tester sees it');
  assert.equal(canary.metrics(CANARY).errors, 0);

  // 4. Blue/green cut-over to v2.1 and retire the canary.
  assert.equal(deployment.deploy('v2.1', ordersService('v2.1', { flags })), GREEN);
  assert.equal(await deployment.switchOver(), GREEN);
  entry = (request) => deployment.handle(request);
  flags.setRollout('express-shipping', 100);
  assert.ok((await get(router, 'user-7')).body.endsWith('+express'));
  flags.kill('express-shipping');
  assert.ok(!(await get(router, 'user-1')).body.endsWith('+express'));
  modernRequests += 2;

  // 5. Instant rollback to v1 on blue.
  deployment.rollback();
  flags.enable('express-shipping');
  assert.equal((await get(router, 'user-1')).body, 'order page /orders/42');
  modernRequests += 1;

  // The sidecar saw every request to the new service and no error survived.
  assert.deepEqual(sidecar.metrics(), [{ route: 'GET /orders/42', count: modernRequests, errors: 0 }]);
  assert.equal((await get(router, 'user-1', '/users/1')).body, 'order page /users/1', 'never migrated');
  assert.equal(sidecar.metrics()[0].count, modernRequests);
  assert.ok(sidecar.log().some((line) => line.endsWith('-> 200 attempts=2')), 'the broken canary was retried');
});
