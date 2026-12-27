/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Admin } from '../../src/admin.js';
import { CLEAN, FLEET, Judge, refused, world } from '../helpers.js';

const MINUTE = 60_000;
const plans = { starter: { shared: { rate: 100, burst: 1e6 }, own: { rate: 1e6, burst: 1e6 } } };

/** Customers on s1; `work` lets them send for some minutes. Work costs what the test says. */
async function busy({ cpuMs = 600, ...options } = {}) {
  const w = await world({ gateway: { plans, timeoutMs: 60_000 }, server: { workMs: { create: cpuMs, totals: 1 } }, ...options });
  const names = ['acme', 'bolt', 'corner'];
  for (const n of names) w.platform.signUp(n, { server: 's1', copy: 's2' });
  await w.go(() => w.gateway.router.refresh());
  const judge = new Judge();
  let n = 0;
  const minute = (sends) => w.go(async () => {
    const end = w.timers.now() + MINUTE;
    const all = Object.entries(sends).flatMap(([tenant, count]) => Array.from({ length: count }, async (_, i) => {
      await w.timers.sleep((i * MINUTE) / count);
      const invoice = { branch: ['berlin', 'rome', 'oslo'][i % 3], customer: `${tenant} ${++n}`, cents: n };
      judge.sent(tenant, invoice);
      const a = await w.ask(tenant, 'POST', '/invoices', { body: invoice, key: `k${n}` });
      if (a.status === 201) judge.acknowledged(tenant, invoice.customer);
      return a.status;
    }));
    const statuses = await Promise.all(all);
    await w.timers.sleep(Math.max(0, end - w.timers.now()));
    return statuses;
  });
  return { ...w, judge, minute, round: () => w.go(() => w.platform.round()) };
}

describe('rounds of the planner', () => {
  it('nothing to do: nobody is moved', async () => {
    const s = await busy();
    for (let i = 0; i < 3; i++) {
      await s.minute({ acme: 20, bolt: 5 });
      assert.equal(await s.round(), null);
    }
  });

  it('a customer who grows gets a server of their own, and the empty one is closed when they grow again', async () => {
    const s = await busy();
    const home = () => {
      const { acme } = s.platform.store.map.units;
      return [acme.server, acme.copy, s.platform.store.map.servers[acme.server].size];
    };
    for (let i = 0; i < 3; i++) await s.minute({ acme: 180, bolt: 5 });
    assert.equal(await s.round(), null);
    assert.equal(await s.round(), null, '2.2 cores with headroom are 27% of the server, and the line is at 30%');
    for (let i = 0; i < 3; i++) await s.minute({ acme: 400, bolt: 5 });
    assert.equal(await s.round(), null, 'once is not enough');
    assert.equal((await s.round()).outcome, 'done');
    assert.deepEqual(home(), ['s5', 's4', 'L']);
    for (let i = 0; i < 3; i++) await s.minute({ acme: 600 });
    for (let i = 0; i < 2; i++) await s.round();
    assert.deepEqual([home(), s.platform.servers.has('s5')], [['s6', 's4', 'XL'], false]);
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });

  it('a split starts servers, forgets the old meter, and closes the server that is empty', async () => {
    const s = await busy({ limits: { ownFrom: 0, confirm: 1 }, cpuMs: 1500 });
    const own = await s.go(() => s.platform.startServer({ zone: 'b', kind: 'own', size: 'XL' }));
    await s.go(() => s.platform.carryOut({ start: [], unit: 'acme', targets: [{ unit: 'acme', server: own, copy: 's4', need: s.platform.store.map.units.acme.need, gb: 1 }], branches: null }));
    for (let i = 0; i < 3; i++) await s.minute({ acme: 600 });
    assert.equal((await s.round()).outcome, 'done');
    const { map } = s.platform.store;
    assert.deepEqual([map.tenants.acme.units, own in map.servers, s.platform.servers.has(own)], [['acme/1', 'acme/2', 'acme/3'], false, false]);
    assert.equal((await s.go(() => s.ask('acme', 'GET', '/totals'))).body.invoices, 1800, 'the router reached no server at the old address, and asked again');
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });

  it('a plan that was made with an old map is not carried out', async () => {
    const s = await busy();
    const old = s.platform.store.map.version;
    s.platform.store.book({});
    const plan = { start: [], unit: 'acme', targets: [{ unit: 'acme', server: 's3', copy: 's2', need: s.platform.store.map.units.acme.need, gb: 1 }], branches: null, version: old };
    await refused('stale', () => s.go(() => s.platform.carryOut(plan)));
  });

  it('a refused move is no accident, and the server that was started for it does not stay', async () => {
    const s = await busy({ limits: { confirm: 1, act: 0, ownFrom: 0 } });
    const open = s.platform.store.openMove.bind(s.platform.store);
    s.platform.store.openMove = (...a) => {
      s.platform.store.book({}); // somebody else was faster
      return open(...a);
    };
    assert.match((await s.round()).outcome, /planned with/);
    assert.deepEqual(Object.keys(s.platform.store.map.servers), ['s1', 's2', 's3', 's4']);
  });

  it('problems for people are logged and counted', async () => {
    const lines = [];
    const s = await busy({ limits: { confirm: 1 }, cpuMs: 6000, server: { workers: 64, workMs: { create: 6000 } }, log: (msg, f) => lines.push({ msg, ...f }) });
    s.platform.meter.branchShares = () => ({});
    for (let i = 0; i < 3; i++) await s.minute({ acme: 300 });
    assert.equal(await s.round(), null);
    assert.match(s.platform.problems[0], /nobody knows its branches/);
    assert.ok(lines.some((l) => l.msg === 'problem'));
    assert.match(s.platform.metrics.render(), /planner_problems 1/);
  });
});

describe('customers who leave', () => {
  it('leave no rows, and not while their server is down', async () => {
    const s = await busy();
    await s.minute({ acme: 3, bolt: 2 });
    s.platform.servers.get('s1').crash();
    await refused('server_down', () => s.platform.signOut('bolt'));
    s.platform.servers.get('s1').restart();
    s.platform.signOut('bolt');
    assert.equal(s.platform.servers.get('s1').db.rows, 3);
    await refused('unknown', () => s.platform.signOut('bolt'));
    await refused('no_server', () => s.platform.signUp('dune', { server: 's9' }));
    await s.go(() => s.gateway.router.refresh());
    assert.equal((await s.go(() => s.ask('bolt', 'GET', '/totals'))).status, 404);
  });

  it('a server with room for its last customers elsewhere is closed', async () => {
    const s = await busy();
    s.platform.signUp('dune', { server: 's3', copy: 's1' });
    s.platform.signUp('edge', { server: 's2', copy: 's3' });
    await s.go(() => s.platform.startServer({ zone: 'b', kind: 'shared', size: 'L' }));
    await s.go(() => s.gateway.router.refresh());
    await s.minute({ acme: 3, dune: 2, edge: 2 });
    assert.equal(await s.go(() => s.platform.tidy(100)), 's5', 'the empty one first');
    const fourth = await s.go(() => s.platform.startServer({ zone: 'd', kind: 'shared', size: 'L' }));
    s.platform.signUp('fern', { server: fourth, copy: 's1', gb: 30 });
    assert.equal(await s.go(() => s.platform.tidy(0.5)), null, 'too many GB');
    const closed = await s.go(() => s.platform.tidy(100));
    assert.equal(closed, 's2');
    assert.ok(Object.values(s.platform.store.map.units).every((u) => u.server !== 's2' && u.copy !== 's2'));
    assert.deepEqual((await s.go(() => s.ask('edge', 'GET', '/totals'))).body.invoices, 2);
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });

  it('and stays open if a move does not work', async () => {
    const s = await busy();
    s.platform.signUp('dune', { server: 's3', copy: 's1' });
    s.platform.signUp('edge', { server: 's2', copy: 's3' });
    s.platform.mover.run = async () => 'called_off';
    assert.equal(await s.go(() => s.platform.tidy(100)), null);
    assert.ok(s.platform.store.map.servers.s3);
  });
});

it('the loops refresh, plan and sweep until they are stopped, and an error does not end them', async () => {
  const lines = [];
  const s = await busy({ log: (msg, f) => lines.push({ msg, ...f }) });
  let rounds = 0;
  const round = s.platform.round.bind(s.platform);
  s.platform.round = async () => {
    if (++rounds === 1) throw new Error('on purpose');
    return round();
  };
  let sweeps = 0;
  s.platform.sweep = async () => sweeps++;
  s.platform.run({ refreshMs: 10, roundMs: 100, sweepMs: 50 });
  s.platform.signUp('late', { server: 's2' });
  await s.timers.run(s.timers.now() + 350);
  assert.ok(s.gateway.router.map.tenants.late);
  assert.deepEqual([rounds, sweeps], [3, 7]);
  assert.ok(lines.some((l) => l.error === 'on purpose'));
  s.platform.stop();
  const stoppedAt = s.timers.now();
  await s.timers.run();
  assert.deepEqual([rounds, s.timers.now()], [3, stoppedAt], 'no timer is left that would keep the process alive');
});

it('what the servers cannot measure stays as it was booked', async () => {
  const s = await busy();
  s.platform.signUp('holder', { server: 's3', need: { cpu: 2, memory: 4, disk: 40, connections: 700 }, gb: 40 });
  await s.go(() => s.gateway.router.refresh());
  for (let hour = 0; hour < 25; hour++) {
    await s.minute({ holder: 2 });
    s.platform.measure();
    await s.timers.run(s.timers.now() + 59 * MINUTE);
  }
  const { need } = s.platform.store.map.units.holder;
  assert.deepEqual([need.memory, need.connections], [4, 700]);
  assert.ok(need.cpu < 0.1 && need.disk > 0 && need.disk < 1, 'CPU and disk are booked as measured, after a day');
});

describe('operators', () => {
  const start = async (lab) => {
    const s = await busy();
    const admin = new Admin(s.platform, { lab });
    const ask = (role, method, path, body = '') => s.go(() => admin.handle({ method, path: `/admin/${path}`, headers: { authorization: `Bearer ${s.platform.adminLogin('oscar', role)}` }, body }));
    return { ...s, admin, operate: ask };
  };

  it('may look, and what the planner would do is shown without counting as a round', async () => {
    const s = await start();
    const placement = (await s.operate('viewer', 'GET', 'placement')).body;
    assert.deepEqual([placement.servers.length, placement.servers[0].customers, placement.units.acme.server], [4, 3, 's1']);
    for (let i = 0; i < 3; i++) await s.minute({ acme: 600, bolt: 200 });
    s.platform.measure();
    for (let i = 0; i < 3; i++) assert.equal((await s.operate('viewer', 'GET', 'plan')).body.proposals[0].unit, 'acme');
    assert.equal((await s.operate('operator', 'POST', 'plan')).body.move, null, 'the first real round');
    assert.equal((await s.operate('operator', 'POST', 'plan')).body.move.outcome, 'done');
    assert.equal((await s.operate('viewer', 'GET', 'moves')).body.moves[0].state, 'done');
    const usage = (await s.operate('viewer', 'GET', 'usage/acme')).body;
    assert.deepEqual([usage.plan, usage.units[0].server, Object.keys(usage.units[0].branches)], ['starter', 's5', ['berlin', 'oslo', 'rome']]);
    assert.equal((await s.operate('viewer', 'GET', 'usage/nobody')).status, 404);
  });

  it('a viewer changes nothing, a customer is nobody here, and both attempts are written down', async () => {
    const s = await start();
    assert.equal((await s.operate('viewer', 'POST', 'planner/off')).status, 403);
    const intruder = await s.admin.handle({ method: 'GET', path: '/admin/placement', headers: { authorization: `Bearer ${s.platform.login('acme')}` }, body: '' });
    assert.equal(intruder.status, 401);
    const { audit } = (await s.operate('viewer', 'GET', 'audit')).body;
    assert.deepEqual(audit.map((a) => [a.who, a.did, a.outcome]), [['oscar', 'POST /admin/planner/off', 'role'], ['nobody', 'GET /admin/placement', 'login']]);
  });

  it('may move somebody by hand, and is told why it does not work', async () => {
    const s = await start();
    const move = (body) => s.operate('operator', 'POST', 'moves', JSON.stringify(body));
    assert.equal((await move({ unit: 'acme', to: 's3', copy: 's2' })).body.outcome, 'done');
    assert.deepEqual([(await move({ unit: 'acme', to: 's3' })).body.error, (await move({ unit: 'nobody', to: 's3' })).status, (await move({ unit: 'bolt', to: 's9' })).body.error, (await s.operate('operator', 'POST', 'moves', '{')).status], ['same_server', 404, 'no_server', 400]);
    assert.equal((await move(null)).status, 404);
    for (const names of [{ to: ['s3'] }, { to: 's3', copy: 5 }, {}]) assert.equal((await move({ unit: 'bolt', ...names })).status, 400);
    assert.equal((await move({ unit: 'constructor', to: 's3' })).status, 404);
  });

  it('may switch the planner off, and break servers only in the lab', async () => {
    const s = await start();
    assert.equal((await s.operate('operator', 'POST', 'planner/off')).body.planner, 'off');
    assert.equal(await s.round(), null);
    assert.equal((await s.operate('operator', 'POST', 'planner/maybe')).status, 404);
    assert.equal((await s.operate('operator', 'POST', 'servers/s1/kill')).status, 404);
    const did = [];
    const lab = await start({ kill: (id) => did.push(`kill ${id}`), restart: (id) => did.push(`restart ${id}`) });
    await lab.operate('operator', 'POST', 'servers/s1/kill');
    await lab.operate('operator', 'POST', 'servers/s1/restart');
    assert.equal((await lab.operate('operator', 'POST', 'servers/s9/kill')).status, 404);
    assert.deepEqual(did, ['kill s1', 'restart s1']);
  });

  it('see our own errors, and the audit log does not grow for ever', async () => {
    const s = await start();
    s.platform.round = async () => {
      throw new Error('a bug');
    };
    assert.deepEqual((await s.operate('operator', 'POST', 'plan')).body, { error: 'internal', message: 'a bug' });
    s.admin.audit = Array(1000).fill({});
    await s.operate('operator', 'POST', 'planner/on');
    assert.equal(s.admin.audit.length, 1000);
  });

  it('strangers cannot push out of the audit log what an operator has done', async () => {
    const s = await start();
    await s.operate('operator', 'POST', 'planner/off');
    for (let i = 0; i < 1100; i++) await s.admin.handle({ method: 'POST', path: `/admin/${i}`, headers: {}, body: '' });
    const { audit } = (await s.operate('viewer', 'GET', 'audit')).body;
    assert.deepEqual([audit.length, audit[0].who, audit[0].did, audit.at(-1).did], [51, 'oscar', 'POST /admin/planner/off', 'POST /admin/1099']);
  });
});

it('the fleet of the examples has three zones', () => assert.equal(new Set(FLEET.map((f) => f.zone)).size, 3));
