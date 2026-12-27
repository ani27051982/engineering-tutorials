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
import { newCtx } from '../../src/store.js';
import { Keyring, signToken, unsignedToken, verifyToken } from '../../src/tokens.js';
import { probe, rebalance, revocation, rotation, rywRun, shutdownRun, zombieLeader } from '../../scripts/scenarios.js';
import { world } from '../helpers.js';

const T0 = 1_765_000_000_000;
const login = (w, user) => w.call({ method: 'POST', path: '/login', body: { user } }).session;
const add = (w, session, sku, cartVersion) => w.call({ method: 'POST', path: '/cart/items', body: { sku }, session, cartVersion });
const cart = (w, session, cartVersion) => w.call({ method: 'GET', path: '/cart', session, cartVersion });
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

it('bug_checkout_cut_during_payment_loses_the_cart', () => {
  const orders = [];
  const w = world(STATELESS, { shared: { paymentMs: 80, onOrder: (o) => orders.push(o) } });
  const s = login(w, 'ann');
  add(w, s, 'sku-1');
  add(w, s, 'sku-2');
  const answers = [];
  const checkout = () => w.cluster.submit({ method: 'POST', path: '/checkout', session: s, ip: '198.51.100.7' }, (out) => answers.push(out));
  checkout();
  w.clock.run(w.clock.now() + 10); // the payment call is under way
  const busy = w.cluster.alive().find((m) => m.inflight > 0);
  w.cluster.remove(busy.id, 'hard');
  w.clock.run(w.clock.now() + 200);
  assert.equal(answers[0].lbError, 'cut');
  assert.deepEqual(orders, []);
  w.cluster.rotation = w.cluster.rotation.filter((id) => id !== busy.id);
  assert.deepEqual(cart(w, s).body.items, ['sku-1', 'sku-2'], 'the shopper still has the cart');

  add(w, s, 'sku-3'); // must not get into an order that may already be paid
  const pending = w.store.view(newCtx()).get('cart:ann').value.order;
  checkout();
  w.clock.run(w.clock.now() + 200);
  assert.equal(answers[1].status, 200);
  assert.deepEqual(answers[1].body, { ordered: ['sku-1', 'sku-2'], order: pending.id }, 'the same order id: the payment is not made twice');
  assert.deepEqual(orders, [{ id: pending.id, user: 'ann', items: ['sku-1', 'sku-2'] }]);
  assert.deepEqual(cart(w, s).body.items, ['sku-3']);
});

it('bug_item_added_while_checkout_takes_the_cart_is_deleted', () => {
  // Another device adds an item right after the first store operation of
  // the checkout. It must end up in the order or stay in the cart.
  const w = world(STATELESS);
  const s = login(w, 'ann');
  add(w, s, 'sku-1');
  let left = 1;
  for (const op of ['_get', '_update', '_del']) {
    const original = w.store[op].bind(w.store);
    w.store[op] = (ctx, key, ...rest) => {
      const r = original(ctx, key, ...rest);
      if (key === 'cart:ann' && left-- > 0) assert.equal(add(w, s, 'sku-2').status, 200);
      return r;
    };
  }
  const ck = w.call({ method: 'POST', path: '/checkout', session: s });
  assert.deepEqual([...ck.body.ordered, ...cart(w, s).body.items], ['sku-1', 'sku-2']);
});

it('bug_ordered_items_still_in_the_cart_after_checkout', () => {
  const w = world(STATELESS, { replicaLagMs: 100 });
  const s = login(w, 'ann');
  const added = add(w, s, 'sku-1');
  w.clock.run(w.clock.now() + 500);
  const ck = w.call({ method: 'POST', path: '/checkout', session: s, cartVersion: added.cartVersion });
  assert.ok(ck.cartVersion > added.cartVersion, 'a checkout is a write: it returns a version too');
  w.clock.run(w.clock.now() + 2);
  assert.deepEqual(cart(w, s, ck.cartVersion).body, { user: 'ann', items: [], from: 'primary' });
});

it('bug_logged_out_token_accepted_by_an_instance_started_later', () => {
  const w = world(STATELESS_TOKENS, { cluster: { hcIntervalMs: 100, hcOffsetMs: 50, bootMs: 1000 } });
  const token = login(w, 'ann');
  const other = login(w, 'bob');
  w.call({ method: 'POST', path: '/logout', session: token });
  w.cluster.rollingDeploy({}); // four new processes: none of them got the message
  w.clock.run(w.clock.now() + 100_000);
  w.cluster.close();
  assert.deepEqual(w.cluster.alive().map((m) => m.id), ['i-5', 'i-6', 'i-7', 'i-8']);
  const statuses = (session) => [1, 2, 3, 4].map(() => w.call({ method: 'GET', path: '/whoami', session }).status);
  assert.deepEqual(statuses(token), [401, 401, 401, 401]);
  assert.deepEqual(statuses(other), [200, 200, 200, 200]);
});

it('bug_cart_looks_empty_after_a_resize_although_the_version_was_sent', () => {
  // The version is a position in the log of one shard: on the new owner an
  // old small number was "reached" before the cart had been replicated.
  let slow = false;
  const w = world(STATELESS, { replicaLagMs: () => (slow ? 50 : 0) });
  const shoppers = Array.from({ length: 200 }, (_, i) => {
    const s = login(w, `u${i}`);
    return { s, user: `u${i}`, v: add(w, s, 'sku-1').cartVersion };
  });
  const write = w.store._write.bind(w.store);
  let copied = 0;
  w.store._write = (...a) => {
    slow = copied++ >= 20; // the replica of the new shard gets 20 keys at once and the rest later
    return write(...a);
  };
  w.store.addShard('s4');
  w.store._write = write;
  const moved = shoppers.filter((x) => w.store.shardOf(`cart:${x.user}`) === 's4');
  assert.ok(moved.length > 20);
  const latest = moved.reduce((m, x) => (x.v > m.v ? x : m));
  assert.ok(add(w, latest.s, 'sku-1').cartVersion > latest.v, 'a version never goes back, also on the new shard');
  const read = () => moved.map((x) => cart(w, x.s, x.v).body);
  assert.deepEqual(read().filter((b) => b.items.length === 0), []);
  w.clock.run(w.clock.now() + 60);
  assert.ok(read().every((b) => b.items.length === 1 && b.from === 'replica'), 'and once the copy has arrived the replica serves again');
});

it('bug_cron_tick_skipped_after_the_leader_left_gracefully', () => {
  const w = world(STATELESS, { instances: 2 });
  const tick = (t) => {
    w.clock.run(w.clock.now() + 60_000);
    w.cluster.cronTick(t);
  };
  tick(1);
  w.cluster.remove('i-1', 'close-first'); // hands its lease back
  tick(2);
  assert.deepEqual([...w.shared.sink.runs], [[1, ['i-1']], [2, ['i-2']]]);
  // A killed leader cannot hand it back: one tick is missed, the next one runs.
  w.cluster.add();
  w.clock.run(w.clock.now() + 1);
  w.cluster.remove('i-2', 'hard');
  tick(3);
  tick(4);
  assert.deepEqual([...w.shared.sink.runs.keys()], [1, 2, 4]);
});

it('bug_old_leader_that_wakes_first_makes_the_tick_run_twice', () => {
  const w = world(STATELESS, { instances: 2 });
  const [a, b] = w.cluster.alive().map((m) => m.inst);
  const stale = a.cronCheck(1); // a decides to run tick 1, then freezes
  w.clock.run(w.clock.now() + w.shared.leaseMs + 1);
  const fresh = b.cronCheck(1); // b takes over
  assert.ok(fresh.token > stale.token);
  assert.equal(a.cronRun(1, stale), true); // a wakes up before b has reached the sink: its token is still the highest seen
  assert.equal(b.cronRun(1, fresh), false, 'the sink has tick 1 already');
  assert.deepEqual(w.shared.sink.runs.get(1), ['i-1']);
});

it('bug_store_error_leaves_a_leader_without_a_fencing_token', () => {
  for (const key of ['lease:reminders', 'lease:reminders:token']) {
    const w = world(STATELESS, { instances: 2 });
    const [a] = w.cluster.alive().map((m) => m.inst);
    w.store.setDown(w.store.shardOf(key), true);
    a.cronTick(1); // must not throw either: a timer calls it
    w.store.setDown(null, false);
    const d = a.cronCheck(2);
    assert.equal(d.run, true);
    assert.ok(d.token >= 1, `${key}: token ${d.token}`);
  }
});

it('bug_saved_write_answered_503_when_only_the_channel_is_down', () => {
  const w = world(STATELESS);
  const down = w.store.shardOf('channel:cart-events');
  const users = Array.from({ length: 40 }, (_, i) => `u${i}`).filter((u) => w.store.shardOf(`cart:${u}`) !== down);
  const shoppers = users.map((u) => login(w, u)).filter((s) => w.store.shardOf(`sess:${s}`) !== down);
  assert.ok(shoppers.length > 5);
  w.store.setDown(down, true);
  for (const s of shoppers) {
    assert.equal(add(w, s, 'sku-7').status, 200);
    assert.deepEqual(cart(w, s).body.items, ['sku-7']);
  }
  assert.equal(w.cluster.alive().reduce((n, m) => n + m.inst.counts.publishFailed, 0), shoppers.length);
});

it('bug_expired_state_is_never_freed', () => {
  const w = world(STATELESS_TOKENS);
  const churn = (n, from) => {
    for (let i = from; i < from + n; i++) {
      const t = login(w, `u${i}`);
      w.call({ method: 'POST', path: '/logout', session: t });
      w.call({ method: 'GET', path: `/products/sku-x${i}` });
      w.clock.run(w.clock.now() + 1000);
    }
  };
  churn(3000, 0); // 50 minutes; a token lives 15.5, a price 1, a rate-limit window 20 s
  const minutesOf = (m) => m * 60;
  for (const m of w.cluster.alive()) {
    assert.ok(m.inst.local.denied.size <= minutesOf(17), `denied ${m.inst.local.denied.size}`);
    assert.ok(m.inst.local.cache.size <= minutesOf(3), `prices ${m.inst.local.cache.size}`);
  }
  for (const s of w.store.shards.values()) {
    assert.ok(s.data.size < 200 && s.replica.size < 200, `${s.id}: ${s.data.size} keys, ${s.replica.size} on the replica`);
    assert.ok(s.log.length < 9000, `${s.id}: log ${s.log.length}`);
  }
});

it('bug_scale_in_of_a_booting_instance_refuses_requests', () => {
  const w = world(STATELESS, { cluster: { hcIntervalMs: 2000, hcOffsetMs: 1300, bootMs: 5000, preStopMs: 5000 } });
  const st = { ok: 0, refused: 0 };
  const t0 = w.clock.now();
  const send = () => {
    w.cluster.submit({ method: 'GET', path: '/products/sku-1', ip: `10.3.0.${(st.ok + st.refused) % 250}` }, (out) => { st[out.lbError ?? 'ok']++; });
    if (w.clock.now() - t0 < 25_000) w.clock.after(10, send);
  };
  send();
  w.clock.after(5000, () => w.cluster.scaleTo(8));
  w.clock.after(8000, () => w.cluster.scaleTo(4)); // the four new ones are still booting
  w.clock.run(t0 + 40_000);
  w.cluster.close();
  assert.equal(st.refused, 0);
  assert.deepEqual(w.cluster.events.filter((e) => e.id === 'i-8').map((e) => e.event), ['boot', 'stop-graceful', 'stopped']);
});
