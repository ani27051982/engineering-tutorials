/**
 * Named regressions: mistakes that are easy to make in this kind of system, some of them made while it was written.
 * The name says which one.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { VirtualClock } from '../../src/clock.js';
import { Admin } from '../../src/admin.js';
import { FairQueue } from '../../src/fair-queue.js';
import { MapStore } from '../../src/map-store.js';
import { routerCopy } from '../../src/placement-map.js';
import { Router } from '../../src/router.js';
import { secrets, signLogin } from '../../src/keys.js';
import { MemoryNet } from '../../src/net.js';
import { needOf } from '../../src/sizer.js';
import { UsageMeter } from '../../src/usage.js';
import { runHistory } from '../shared/history.js';
import { CLEAN, Judge, mapWith, refused, shareOf, world } from '../helpers.js';

const invoice = (customer, branch = 'berlin') => ({ branch, customer, cents: 100 });

/** acme on s1 and bolt next to it. */
async function start(options) {
  const w = await world(options);
  w.platform.signUp('acme', { server: 's1', copy: 's2' });
  w.platform.signUp('bolt', { server: 's1', copy: 's2' });
  await w.go(() => w.gateway.router.refresh());
  const move = (o = {}) => ({ start: [], unit: 'acme', targets: [{ unit: 'acme', server: 's3', copy: 's2', need: w.platform.store.map.units.acme.need, gb: 1 }], branches: null, ...o });
  const split = { start: ['a', 'b'].map((zone, i) => ({ server: `n${i}`, zone, kind: 'own', size: 'S' })), targets: [1, 2].map((i) => ({ unit: `acme/${i}`, server: `n${i - 1}`, copy: null, need: shareOf(0.01), gb: 1 })), branches: { berlin: 0, rome: 1 } };
  return { ...w, move, split };
}

describe('customers stay apart', () => {
  it('bug_query_without_the_tenant_filter_shows_other_customers', async () => {
    const seen = async (rowSecurity) => {
      const { ask, go } = await start({ database: { rowSecurity } });
      await go(() => ask('bolt', 'POST', '/invoices', { body: invoice('secret') }));
      return JSON.stringify((await go(() => ask('acme', 'GET', '/reports/largest'))).body);
    };
    assert.match(await seen(false), /secret/, 'the bug: the query names no customer');
    assert.equal(await seen(true), '{"largest":[]}');
  });

  it('bug_tenant_taken_from_a_header', async () => {
    const { ask, go } = await start();
    await go(() => ask('bolt', 'POST', '/invoices', { body: invoice('secret') }));
    for (const name of ['x-tenant', 'x-tenant-id', 'tenant', 'x-customer']) assert.deepEqual((await go(() => ask('acme', 'GET', '/totals', { headers: { [name]: 'bolt' } }))).body, { invoices: 0, cents: 0 });
  });

  it('bug_idempotency_key_of_one_customer_answers_another', async () => {
    const { ask, go } = await start();
    await go(() => ask('bolt', 'POST', '/invoices', { body: invoice('secret'), key: 'same' }));
    const a = await go(() => ask('acme', 'POST', '/invoices', { body: invoice('mine'), key: 'same' }));
    assert.deepEqual([a.status, a.body.customer], [201, 'mine']);
  });
});

describe('what comes from outside', () => {
  it('bug_branch_in_a_list_overwrites_the_first_invoice', async () => {
    const { ask, go } = await start();
    await go(() => ask('acme', 'POST', '/invoices', { body: { branch: 'berlin', customer: 'Mia', cents: 4200 } }));
    // As text, ["berlin"] is "berlin". As the key of a counter it is a new branch each time, so its invoice is number 1.
    assert.equal((await go(() => ask('acme', 'POST', '/invoices', { body: { branch: ['berlin'], customer: 'Noor', cents: 1 } }))).status, 400);
    assert.equal((await go(() => ask('acme', 'POST', '/invoices/berlin-1/move', { body: { branch: ['rome'] } }))).status, 400);
    assert.deepEqual((await go(() => ask('acme', 'GET', '/totals'))).body, { invoices: 1, cents: 4200 });
  });

  it('bug_empty_variable_is_a_key_that_everybody_knows', async () => {
    const { ask, go, timers } = await start({ keys: secrets({ LOGIN_KEY: '', ADMIN_KEY: '', HOP_KEY: '', CONTROL_KEY: '' }) });
    const forged = signLogin('', { sub: 'bolt', aud: 'customer', exp: timers.now() + 1e6 });
    assert.equal((await go(() => ask('bolt', 'GET', '/totals', { token: forged }))).status, 401);
  });

  it('bug_unit_in_a_list_opens_a_move_that_never_ends', async () => {
    const s = await start();
    const admin = new Admin(s.platform);
    const post = (body) => s.go(() => admin.handle({ method: 'POST', path: '/admin/moves', headers: { authorization: `Bearer ${s.platform.adminLogin('oscar', 'operator')}` }, body: JSON.stringify(body) }));
    assert.equal((await post({ unit: ['acme'], to: 's3' })).status, 404);
    assert.deepEqual(s.platform.store.unfinished(), []);
    assert.equal((await post({ unit: 'acme', to: 's3' })).body.outcome, 'done');
  });
});

describe('moves', () => {
  it('bug_owner_checked_before_the_queue_and_not_in_the_commit', async () => {
    // The write waits in the queue of the old server while the customer is fenced, copied and gone.
    const s = await start({ server: { workers: 1, workMs: { create: 100, totals: 1 } } });
    const judge = new Judge();
    const writes = await s.go(async () => {
      const all = Promise.all([1, 2, 3].map(async (n) => {
        judge.sent('acme', invoice(`c${n}`));
        const a = await s.ask('acme', 'POST', '/invoices', { body: invoice(`c${n}`), key: `k${n}` });
        if (a.status === 201) judge.acknowledged('acme', `c${n}`);
        return a.status;
      }));
      await s.timers.sleep(110);
      assert.equal((await s.platform.carryOut(s.move())).outcome, 'done');
      return all;
    });
    assert.deepEqual(writes, [201, 201, 201]);
    assert.equal(s.platform.servers.get('s3').db.rows, 3);
    assert.deepEqual(judge.verdict(s.platform), CLEAN);
  });

  it('bug_idempotency_keys_left_behind_so_a_repeat_is_doubled', async () => {
    const s = await start();
    await s.go(() => s.ask('acme', 'POST', '/invoices', { body: invoice('Mia'), key: 'k' }));
    await s.go(() => s.platform.carryOut(s.move()));
    assert.equal((await s.go(() => s.ask('acme', 'POST', '/invoices', { body: invoice('Mia'), key: 'k' }))).status, 200);
    assert.equal((await s.go(() => s.ask('acme', 'GET', '/totals'))).body.invoices, 1);
  });

  it('bug_broken_write_sent_again_by_the_router', async () => {
    const s = await start();
    const { call } = s.platform.net;
    s.platform.net.call = async (...a) => {
      const answer = await call.apply(s.platform.net, a);
      s.platform.net.call = call;
      throw Object.assign(new Error('reset'), { nothingDone: false, was: answer.status }); // done, and the answer is lost
    };
    assert.equal((await s.go(() => s.ask('acme', 'POST', '/invoices', { body: invoice('Mia') }))).status, 502, 'without a key only the client can know what it wants');
    assert.equal((await s.go(() => s.ask('acme', 'GET', '/totals'))).body.invoices, 1);
  });

  it('bug_reads_served_behind_the_fence', async () => {
    const s = await start();
    const { db } = s.platform.servers.get('s1');
    db.fence({ unit: 'acme', tenant: 'acme', token: [1, 1, 1] });
    await refused('paused', () => db.transaction({ unit: 'acme', tenant: 'acme', epoch: 1 }, (session) => session.select()));
  });

  it('bug_two_planners_put_two_customers_into_the_same_gap', async () => {
    const map = mapWith({ a: ['s1', 0.5], b: ['s1', 0.5], c: ['s2', 0.4] }, { s1: ['a'], s2: ['b'] });
    const store = new MapStore({ timers: new VirtualClock(), map });
    const seen = store.map.version;
    const to = (unit) => ({ unit, targets: [{ unit, server: 's2', copy: null, need: shareOf(0.5), gb: 1 }] });
    store.openMove(to('a'), seen);
    await refused('stale', () => store.openMove(to('b'), seen));
    await refused('no_room', () => store.openMove(to('b'), store.map.version));
  });

  it('bug_dead_target_blocks_the_customer_for_ever', async () => {
    const s = await start();
    s.platform.mover.after = (step) => {
      if (step === 'import' || step === 'follow') s.platform.servers.get('s3').crash();
    };
    assert.equal((await s.go(() => s.platform.carryOut(s.move()))).outcome, 'called_off');
    s.platform.mover.after = () => {};
    const elsewhere = s.move({ targets: [{ unit: 'acme', server: 's2', copy: 's1', need: shareOf(0.01), gb: 1 }] });
    assert.equal((await s.go(() => s.platform.carryOut(elsewhere))).outcome, 'done', 'while s3 is still dead');
  });

  it('bug_long_copy_taken_away_from_a_mover_that_is_alive', async () => {
    const slow = (p) => new MemoryNet({ servers: p.servers, timers: p.timers, controlKey: p.keys.control, delay: () => 50 });
    const s = await start({ net: slow, mover: { pageSize: 10 }, store: { leaseMs: 1000 } });
    s.platform.servers.get('s1').db.transaction({ unit: 'acme', tenant: 'acme', epoch: 1 }, (x) => {
      for (let i = 1; i <= 300; i++) x.put({ tenant: 'acme', id: `berlin-${i}`, branch: 'berlin', customer: 'old', cents: 1, state: 'open', at: 0 });
    });
    let copies = 0;
    s.platform.mover.after = (step) => (copies += step === 'follow' ? 1 : 0);
    s.platform.run({ sweepMs: 500 });
    const began = s.timers.now();
    assert.equal((await s.go(() => s.platform.carryOut(s.move()))).outcome, 'done');
    assert.ok(s.timers.now() - began > 5000, 'five times as long as the lease');
    assert.deepEqual([copies, s.platform.store.moves.get(1).term], [1, 1]);
    s.platform.stop();
  });

  it('bug_pause_grows_with_the_rows_because_they_are_counted_behind_the_fence', async () => {
    const s = await start();
    const rows = Array.from({ length: 2000 }, (_, i) => ({ tenant: 'acme', id: `berlin-${i + 1}`, branch: 'berlin', customer: 'old', cents: 1, state: 'open', at: 0 }));
    s.platform.servers.get('s1').db.transaction({ unit: 'acme', tenant: 'acme', epoch: 1 }, (x) => rows.forEach((r) => x.put(r)));
    let read = 0;
    s.platform.mover.after = (step) => {
      if (step !== 'fence') return;
      for (const id of ['s1', 's3']) {
        const table = s.platform.servers.get(id).db.invoices.get('acme');
        table.values = () => (read += table.size) && Map.prototype.values.call(table);
      }
    };
    assert.equal((await s.go(() => s.platform.carryOut(s.move()))).outcome, 'done');
    assert.equal(read, 0, 'nobody goes through the rows while the customer waits');
  });

  it('bug_held_requests_open_the_breaker_for_the_neighbours', async () => {
    const s = await start({ gateway: { plans: { starter: { shared: { rate: 1e6, burst: 1e6 }, own: { rate: 1e6, burst: 1e6 } } } } });
    s.platform.servers.get('s1').db.fence({ unit: 'acme', tenant: 'acme', token: [1, 1, 1] }); // and then the mover dies
    const [bolt, acme] = await s.go(async () => {
      const held = Array.from({ length: 40 }, async (_, i) => {
        await s.timers.sleep(i); // so that some of them have a millisecond left for the last try
        return s.ask('acme', 'GET', '/totals');
      });
      const seen = [];
      for (let i = 0; i < 250; i++) {
        seen.push((await s.ask('bolt', 'GET', '/totals')).status);
        await s.timers.sleep(10);
      }
      return [seen, (await Promise.all(held)).map((a) => a.status)];
    });
    assert.deepEqual([...new Set(bolt)], [200], 'the server is up and answers');
    assert.deepEqual([...new Set(acme)], [504]);
  });
});

describe('split customers', () => {
  it('bug_total_of_one_part_after_a_split', async () => {
    const s = await start();
    for (const branch of ['berlin', 'rome', 'rome']) await s.go(() => s.ask('acme', 'POST', '/invoices', { body: invoice('Mia', branch) }));
    await s.go(() => s.platform.carryOut(s.move(s.split)));
    assert.equal(s.gateway.router.map.tenants.acme.units.length, 1, 'the router knows of no split');
    assert.deepEqual((await s.go(() => s.ask('acme', 'GET', '/totals'))).body, { invoices: 3, cents: 300 });
  });

  it('bug_move_to_a_branch_on_another_server_written_to_the_wrong_part', async () => {
    const s = await start();
    await s.go(() => s.ask('acme', 'POST', '/invoices', { body: invoice('Mia', 'berlin') }));
    await s.go(() => s.platform.carryOut(s.move(s.split)));
    // The router still has the map from before the split, where both branches were in one place.
    const a = await s.go(() => s.ask('acme', 'POST', '/invoices/berlin-1/move', { body: { branch: 'rome' } }));
    assert.deepEqual([a.status, a.body.error], [409, 'two_places']);
    assert.deepEqual((await s.go(() => s.ask('acme', 'GET', '/totals'))).body, { invoices: 1, cents: 100 });
  });
});

describe('planning', () => {
  it('bug_one_bad_minute_seen_twice_moves_a_customer', async () => {
    const open = { rate: 1e6, burst: 1e6 };
    const s = await start({ server: { workMs: { create: 1000 } }, gateway: { plans: { starter: { shared: open, own: open } }, timeoutMs: 1e6 } });
    const [MINUTE, DAY] = [60_000, 24 * 3_600_000];
    const send = (from, minutes, perSecond) => {
      for (let i = 0; i < minutes * 60 * perSecond; i++) s.timers.after(from + (i * 1000) / perSecond - s.timers.now(), () => s.ask('acme', 'POST', '/invoices', { body: invoice(`c${from} ${i}`) }));
    };
    const home = () => s.platform.store.map.servers[s.platform.store.map.units.acme.server].kind;
    s.platform.run({ refreshMs: DAY, sweepMs: DAY }); // the rounds are as far apart as in the service
    const after = DAY + 90 * MINUTE; // on the first day nothing is booked smaller again
    send(after, 1, 6); // six of eight cores, for one minute
    await s.timers.run(after + 15 * MINUTE);
    assert.equal(home(), 'shared');
    assert.equal(s.platform.planner.seen.size, 0);
    send(after + 15 * MINUTE, 10, 5); // and this is no accident
    await s.timers.run(after + 30 * MINUTE);
    assert.equal(home(), 'own');
    s.platform.stop();
  });

  it('bug_limited_customer_looks_small_and_is_never_moved', () => {
    const meter = new UsageMeter();
    for (let i = 0; i < 100; i++) (i < 30 ? meter.request('acme', { cpuMs: 1500 }, 1) : meter.refused('acme', 1));
    const need = (cpu) => needOf({ hours: [], recentCpu: cpu, booked: shareOf(0.01) }).cpu;
    assert.equal(need(meter.recentCpu('acme', 60_000, 1)), 3, '2.5 cores were wanted, plus 20%');
    assert.equal(Math.round(need((30 * 1500) / 60_000) * 10) / 10, 0.9, 'the bug: only what the limit let through');
  });

  it('bug_growth_of_one_night_hidden_in_two_weeks_of_history', () => {
    const calm = Array(14 * 24).fill({ cpu: 0.5, memory: 1, disk: 1, connections: 1 });
    const hours = [...calm.slice(1), { cpu: 5, memory: 1, disk: 1, connections: 1 }];
    assert.equal(needOf({ hours, recentCpu: 0, booked: calm[0] }).cpu, 0.6, 'the percentile alone has not noticed');
    assert.equal(needOf({ hours, recentCpu: 5, booked: calm[0] }).cpu, 6);
  });

  it('bug_customer_with_no_history_booked_as_nothing', () => {
    assert.equal(needOf({ hours: [], recentCpu: 0, booked: shareOf(0.3) }).cpu, shareOf(0.3).cpu, 'a part that was just cut off has no history yet');
  });
});

describe('queue and router', () => {
  it('bug_idle_customer_saves_up_turns_and_then_starves_the_others', () => {
    const order = [];
    const q = new FairQueue({ workers: 1, start: (job) => order.push(job) });
    for (let i = 0; i < 60; i++) q.offer({ tenant: 'steady', cost: 1 });
    while (order.length < 50) q.done(order.at(-1));
    for (let i = 0; i < 20; i++) q.offer({ tenant: 'newcomer', cost: 1 });
    while (order.length < 60) q.done(order.at(-1));
    assert.equal(order.slice(50).filter((j) => j.tenant === 'steady').length, 5, 'half of the next ten turns');
  });

  it('bug_new_customer_is_unknown_because_somebody_else_had_just_asked_for_the_map', async () => {
    const timers = new VirtualClock();
    const map = mapWith({ acme: ['s1', 0.1] });
    const router = new Router({
      timers, key: 'k', net: {}, fetchMap: async () => {
        const answer = routerCopy(map);
        await timers.sleep(10); // on its way
        return answer;
      },
    });
    await timers.settle(async () => {
      const first = router.refresh();
      await timers.sleep(5);
      Object.assign(map, mapWith({ acme: ['s1', 0.1], newcomer: ['s1', 0.1] }), { version: 2 }); // signs up now
      assert.deepEqual((await router.tenant('newcomer')).units, ['newcomer']);
      await first;
    });
  });

  it('bug_customer_called_constructor_finds_something_in_the_map', async () => {
    const s = await start();
    for (const name of ['constructor', 'toString', '__proto__']) assert.equal((await s.go(() => s.ask(name, 'GET', '/totals'))).status, 404, name);
    s.platform.signUp('constructor', { server: 's1', copy: 's2' }); // and a company may be called that
    assert.equal((await s.go(() => s.ask('constructor', 'GET', '/totals'))).status, 200);
  });
});

it('bug_property_test_without_teeth', async () => {
  // The same histories with the two most important rules switched off, one at a time. They must fail.
  const sabotages = {
    'a fence that does not close': (db) => {
      const fence = db.fence.bind(db);
      db.fence = (a) => {
        fence(a);
        db.units.get(a.unit).state = 'open';
        return {};
      };
    },
    'a commit that does not look at the owner': (db) => {
      const transaction = db.transaction.bind(db);
      db.transaction = (who, work) => {
        const u = db.units.get(who.unit);
        if (!u || (u.state !== 'fenced' && u.state !== 'staged')) return transaction(who, work);
        const { state, epoch } = u;
        Object.assign(u, { state: 'open', epoch: who.epoch });
        try {
          return transaction(who, work);
        } finally {
          Object.assign(u, { state, epoch });
        }
      };
    },
  };
  for (const [what, change] of Object.entries(sabotages)) {
    let found = 0;
    for (let seed = 1; seed <= 6; seed++) {
      await runHistory(seed, { sabotage: ({ platform }) => [...platform.servers.values()].forEach((s) => change(s.db)) }).catch(() => found++);
    }
    assert.ok(found >= 3, `${what}: found in ${found} of 6 histories`);
  }
});
