/**
 * The failure test that the design promises, over real HTTP: the largest customer grows tenfold overnight.
 *
 * The time of limits, meters and leases is moved by the test, minute by minute. So a busy machine makes this test
 * slower, and changes nothing about what happens in it. A minute holds as many requests as the test sends.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { afterEach, beforeEach, describe, it } from 'node:test';
import { CLEAN, Judge, service, steppedTime, until } from '../helpers.js';

const MINUTE = 60_000;
const SMALL = ['bolt', 'corner', 'dune'];
const BRANCHES = ['berlin', 'paris', 'rome', 'oslo'];
/** Tokens refill completely in a minute, so exactly `burst` requests of a minute get through. */
const plans = { enterprise: { shared: { rate: 1, burst: 30 }, own: { rate: 100, burst: 6000 } }, starter: { shared: { rate: 1, burst: 30 }, own: { rate: 1, burst: 30 } } };

describe('the largest customer grows tenfold overnight', () => {
  let s;
  let time;
  let judge;
  let n;

  const start = async (options = {}) => {
    time = steppedTime();
    s = await service({ timers: time, gateway: { plans, timeoutMs: 1e9 }, store: { leaseMs: MINUTE }, ...options });
    s.platform.signUp('acme', { plan: 'enterprise', server: 's1', copy: 's2' });
    for (const name of SMALL) s.platform.signUp(name, { server: 's1', copy: 's3' });
    await s.gateway.router.refresh();
    judge = new Judge();
    n = 0;
  };
  /** One request with an invoice of its own. */
  const write = async (tenant) => {
    const invoice = { branch: BRANCHES[n % 4], customer: `${tenant} ${++n}`, cents: n };
    judge.sent(tenant, invoice);
    const { status } = await s.ask(tenant, 'POST', '/invoices', { body: invoice, key: `k${n}` });
    if (status === 201) judge.acknowledged(tenant, invoice.customer);
    return status;
  };
  /** Everything that is sent in one minute, at the same time. */
  const minute = async (ofAcme, meanwhile = null) => {
    const [big, small, done] = await Promise.all([
      Promise.all(Array.from({ length: ofAcme }, () => write('acme'))),
      Promise.all(SMALL.flatMap((name) => [write(name), write(name), s.ask(name, 'GET', '/reports/largest').then((a) => (a.body.largest.every((r) => r.customer.startsWith(name)) ? 200 : 'a foreign row'))])),
      meanwhile, // before the time moves on: a signed command is good for ten seconds
    ]);
    time.advance(MINUTE);
    assert.deepEqual(small.filter((x) => x !== 200 && x !== 201), [], 'no small customer is refused, ever');
    return { served: big.filter((x) => x === 201).length, refused: big.filter((x) => x === 429).length, ...(done && { outcome: done.outcome }) };
  };
  const placeOf = (tenant) => s.platform.store.map.tenants[tenant].units.map((u) => `${s.platform.store.map.servers[s.platform.store.map.units[u].server].kind} ${s.platform.store.map.servers[s.platform.store.map.units[u].server].size}`);

  afterEach(() => s.close());

  describe('and fits on a server', () => {
    // One invoice is 1.5 s of CPU: 10 a minute are a quarter of a core, 100 a minute are 2.5 cores.
    beforeEach(() => start({ server: { workMs: { create: 1500, largest: 1, totals: 1 } } }));

    it('the limit acts at once, the small ones notice nothing, it gets its own server, and nothing is lost', async () => {
      for (let i = 0; i < 3; i++) {
        assert.deepEqual(await minute(10), { served: 10, refused: 0 });
        assert.equal(await s.platform.round(), null);
      }
      for (let i = 0; i < 3; i++) assert.deepEqual(await minute(100), { served: 30, refused: 70 }, 'from the first minute on');
      await s.platform.round();
      assert.deepEqual(placeOf('acme'), ['shared L'], 'one look is not enough');
      // The move, with everybody writing. Whoever comes in the wrong moment waits at the router.
      assert.deepEqual(await minute(25, s.platform.round()), { served: 25, refused: 0, outcome: 'done' });
      assert.deepEqual(placeOf('acme'), ['own L']);
      await s.gateway.router.refresh();
      assert.deepEqual(await minute(100), { served: 100, refused: 0 }, 'all of it, on their own server');
      assert.deepEqual(judge.verdict(s.platform), CLEAN);
      assert.equal((await s.ask('acme', 'GET', '/totals')).body.invoices, 245);
      for (let i = 0; i < 4; i++) assert.equal(await s.platform.round(), null, 'and that was all');
    });

    it('the planner is down all night: the limit holds, everybody is served, and the first round in the morning helps', async () => {
      assert.equal((await s.operate('operator', 'POST', '/admin/planner/off')).status, 200);
      s.platform.store.down = true; // the map store as well
      const { fetches } = s.gateway.router.stats;
      for (let i = 0; i < 6; i++) {
        assert.deepEqual(await minute(100), { served: 30, refused: 70 });
        assert.equal(await s.platform.round(), null);
      }
      assert.equal(s.gateway.router.stats.fetches, fetches, 'no request has asked for a map');
      s.platform.store.down = false;
      await s.operate('operator', 'POST', '/admin/planner/on');
      await s.platform.round();
      assert.equal((await s.platform.round()).outcome, 'done');
      assert.deepEqual(placeOf('acme'), ['own L']);
      assert.deepEqual(judge.verdict(s.platform), CLEAN);
    });

    it('the target server dies during the move: the customer stays where they are, and the next attempt works', async () => {
      let killed = null;
      s.platform.mover.after = async (step) => {
        if (step !== 'import' || killed) return;
        killed = s.platform.store.unfinished()[0].targets[0].server;
        await s.kill(killed);
      };
      for (let i = 0; i < 3; i++) await minute(100);
      await s.platform.round();
      assert.deepEqual(await minute(20, s.platform.round()), { served: 20, refused: 0, outcome: 'called_off' });
      assert.deepEqual(placeOf('acme'), ['shared L']);
      assert.equal(killed in s.platform.store.map.servers, false, 'the dead server is not kept');
      for (let i = 0; i < 3; i++) await minute(100);
      await until('the next move', async () => (await s.platform.round())?.outcome === 'done');
      assert.deepEqual(placeOf('acme'), ['own L']);
      assert.deepEqual(judge.verdict(s.platform), CLEAN);
    });
  });

  it('and fits on none: it is split along its branches while it writes', async () => {
    // 100 a minute are 13 cores here, and with 20% on top no server stays calm.
    await start({ server: { workMs: { create: 8000, largest: 1, totals: 1 } } });
    for (let i = 0; i < 3; i++) await minute(100);
    await s.platform.round();
    assert.deepEqual(await minute(25, s.platform.round()), { served: 25, refused: 0, outcome: 'done' });
    assert.deepEqual(placeOf('acme'), ['own XL', 'own XL']);
    await s.gateway.router.refresh();
    assert.deepEqual(await minute(100), { served: 100, refused: 0 });
    assert.equal((await s.ask('acme', 'GET', '/totals')).body.invoices, 90 + 25 + 100, 'the total over both parts');
    assert.deepEqual(judge.verdict(s.platform), CLEAN);
  });
});
