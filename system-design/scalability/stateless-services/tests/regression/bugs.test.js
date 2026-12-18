/**
 * Regression tests, one per bug this lesson shows. Each test names the
 * bug, reproduces it with the stateful (or naive) setting, and checks
 * that the fix makes it go away. They run on the virtual clock.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { it } from 'node:test';
import { STATEFUL, STATELESS, STATELESS_TOKENS } from '../../src/app.js';
import { HashRing, ModuloRouter, movedKeys } from '../../src/hash.js';
import { Keyring, signToken, unsignedToken, verifyToken } from '../../src/tokens.js';
import { probe, rebalance, revocation, rotation, rywRun, shutdownRun, zombieLeader } from '../../scripts/scenarios.js';
import { world } from '../helpers.js';

const T0 = 1_765_000_000_000;
const stateful = probe(STATEFUL);
const stateless = probe(STATELESS);

it('bug_stateful_session_logs_user_out_behind_round_robin', () => {
  assert.equal(stateful.loggedOutOf8, 6, 'only the instance that issued the session knows it (2 of 8 requests)');
  assert.equal(stateless.loggedOutOf8, 0);
});

it('bug_cart_items_vanish_on_another_instance', () => {
  assert.equal(stateful.checkoutItemsOf8, 0);
  assert.equal(stateless.checkoutItemsOf8, 8);
});

it('bug_local_rate_limit_multiplied_by_instance_count', () => {
  assert.equal(stateful.botAllowedOf100, 80, '20 per instance x 4 instances');
  assert.equal(stateless.botAllowedOf100, 20);
});

it('bug_upload_404_on_other_instance', () => {
  // With sessions fixed but files still on local disk, 3 of 4 reads miss.
  assert.equal(probe({ ...STATEFUL, sessions: 'store', cart: 'store' }).uploadReadsFailedOf4, 3);
  assert.equal(stateless.uploadReadsFailedOf4, 0);
});

it('bug_cron_runs_once_per_instance', () => {
  assert.equal(stateful.cronRunsFor10Ticks, 40);
  assert.equal(stateless.cronRunsFor10Ticks, 10);
  assert.equal(probe({ ...STATELESS, jobs: 'once' }).cronRunsFor10Ticks, 10);
});

it('bug_pubsub_missing_notification_on_other_instance', () => {
  assert.equal(probe({ ...STATELESS, fanout: 'local' }).notificationsOf16, 4, 'only the socket on the instance that served the write hears it');
  assert.equal(stateless.notificationsOf16, 16);
});

it('bug_stale_local_price_cache_after_update', () => {
  assert.equal(stateful.stalePriceOf4, 3);
  assert.equal(stateless.stalePriceOf4, 0);
});

it('bug_local_config_drift_after_change', () => {
  assert.equal(stateful.instancesOnOldConfigOf4, 4);
  assert.equal(stateless.instancesOnOldConfigOf4, 0);
});

it('bug_deploy_loses_sessions_and_carts', () => {
  assert.equal(stateful.sessionSurvivesDeploy, false);
  assert.equal(stateless.sessionSurvivesDeploy, true);
  assert.equal(stateless.cartItemsAfterDeployOf2, 2);
});

it('bug_hard_kill_loses_inflight_requests_on_deploy', () => {
  const hard = shutdownRun('hard', 0);
  assert.ok(hard.cut >= 1 && hard.refused > 0);
  const ok = shutdownRun('graceful', 5000);
  assert.equal(ok.refused + ok.cut, 0);
});

it('bug_close_listener_before_readiness_refuses_requests', () => {
  const r = shutdownRun('close-first', 0);
  assert.equal(r.cut, 0, 'in-flight requests finish');
  assert.ok(r.refused > 0, 'but the balancer keeps sending new ones to a closed port until its checks notice');
});

it('bug_prestop_shorter_than_health_check_window_refuses_requests', () => {
  const short = shutdownRun('graceful', 1000);
  assert.ok(short.leftRotationAfterSec > 1, 'the balancer needs about 2 checks to take it out');
  assert.ok(short.refused > 0);
  assert.equal(shutdownRun('graceful', 5000).refused, 0);
});

it('bug_logged_out_token_still_accepted_without_deny_list', () => {
  assert.equal(revocation('none').acceptedLater, 30, 'valid until it expires');
  assert.equal(revocation('store').acceptedLater, 0);
  assert.equal(revocation('pushed').acceptedLater, 0);
});

it('bug_deny_list_entry_expires_before_token_with_clock_skew', () => {
  // The verifier accepts a token up to SKEW_SEC after `exp`, so the deny
  // entry must live until exp + skew. Without the skew it expires 30 s
  // too early and the logged-out token works again for those 30 s.
  for (const denyList of ['store', 'pushed']) {
    const run = (skew) => {
      const w = world({ ...STATELESS_TOKENS, denyList });
      for (const m of w.cluster.alive()) m.inst.denySkewSec = skew;
      const token = w.call({ method: 'POST', path: '/login', body: { user: 'gus' } }).session;
      w.call({ method: 'POST', path: '/logout', session: token });
      const exp = JSON.parse(Buffer.from(token.split('.')[1], 'base64url').toString()).exp;
      w.clock.run(exp * 1000 + 10_000); // 10 s after exp: inside the skew
      return w.call({ method: 'GET', path: '/whoami', session: token }).status;
    };
    assert.equal(run(0), 200, `${denyList}: the bug`);
    assert.equal(run(30), 401, `${denyList}: the fix`);
  }
});

it('bug_rotated_key_retired_too_early_logs_everyone_out', () => {
  assert.equal(rotation(5).loggedOutEarly, 59);
  assert.equal(rotation(15).loggedOutEarly, 0);
});

it('bug_token_alg_none_accepted', () => {
  const ring = new Keyring({ seed: 'bug' });
  const now = T0;
  const claims = { sub: 'admin', jti: 'x', iat: now / 1000, exp: now / 1000 + 900 };
  assert.deepEqual(verifyToken(unsignedToken(claims), ring, now), { ok: false, reason: 'alg' });
  assert.equal(verifyToken(signToken(claims, ring), ring, now).ok, true);
});

it('bug_stale_cart_read_from_lagging_replica', () => {
  assert.ok(rywRun('model', 'replica', 300).stalePct > 30);
  assert.equal(rywRun('model', 'replica-ryw', 300).stalePct, 0);
});

it('bug_modulo_sharding_moves_most_sessions_on_resize', () => {
  const keys = Array.from({ length: 20_000 }, (_, i) => `sess:${i}`);
  const four = ['s0', 's1', 's2', 's3'];
  const ring = movedKeys(() => new HashRing(four), (r) => r.add('s4'), keys);
  const mod = movedKeys(() => new ModuloRouter(four), (r) => r.add('s4'), keys);
  assert.ok(mod.movedPct > 75);
  assert.ok(ring.movedPct < 30);
  assert.equal(rebalance('ring', true).sessionsFoundPct, 100, 'copy before switching: nobody is logged out');
});

it('bug_leader_lease_without_fencing_runs_job_twice', () => {
  assert.equal(zombieLeader(false).runsOfTick2, 2);
  const f = zombieLeader(true);
  assert.equal(f.runsOfTick2, 1);
  assert.equal(f.rejected, 1);
});

it('bug_rate_limit_fails_closed_when_store_down', () => {
  // The shared limiter fails open: a store outage must not turn into a 429
  // storm on pages that do not need the store (the price is cached).
  const w = world(STATELESS);
  for (let i = 0; i < 4; i++) w.call({ method: 'GET', path: '/products/sku-1' }); // warm every cache
  w.store.setDown(null, true);
  const codes = [];
  for (let i = 0; i < 4; i++) codes.push(w.cluster.call({ method: 'GET', path: '/products/sku-1', ip: '198.51.100.1' }).status);
  assert.deepEqual(codes, [200, 200, 200, 200]);
  const failOpen = w.cluster.alive().reduce((t, m) => t + m.inst.counts.rateLimitFailOpen, 0);
  assert.equal(failOpen, 4);
});
