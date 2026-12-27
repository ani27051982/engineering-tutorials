/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import { beforeEach, describe, it } from 'node:test';
import { VirtualClock } from '../../src/clock.js';
import { Broken, NotReached } from '../../src/errors.js';
import { checkCall } from '../../src/keys.js';
import { routerCopy } from '../../src/placement-map.js';
import { Router } from '../../src/router.js';
import { mapWith, refused } from '../helpers.js';

const ok = (body = {}, status = 200) => ({ status, body });
const no = (status, code, more = {}) => ({ status, body: { error: code, message: code }, more, nothingDone: true });

let timers;
let map;
let answers; // server -> what it says next: a value, an error, or a function of the call
let calls;
let router;

/** A router whose servers are played by `answers`. */
function make(options = {}) {
  const net = {
    async call(server, call) {
      calls.push(`${call.method === 'GET' ? '' : 'write '}${call.unit}@${call.epoch} ${server}`);
      checkCall('k', call, { server, now: timers.now() });
      await timers.sleep(1);
      const list = answers[server] ?? [];
      const next = list.length > 1 ? list.shift() : list[0] ?? ok();
      if (next instanceof Error) throw next;
      return typeof next === 'function' ? next(call) : next;
    },
  };
  return new Router({ fetchMap: async () => routerCopy(map), net, key: 'k', timers, ...options });
}

const ask = (method, path, { tenant = 'acme', body = '', ms = 1000 } = {}) => timers.settle(() => router.forward({ tenant, method, path, query: '', body, requestId: 'r', deadline: timers.now() + ms }));
const read = (o) => ask('GET', '/invoices/berlin-1', o);
const write = (o) => ask('POST', '/invoices', { body: '{"branch":"berlin","customer":"M","cents":1}', ...o });

beforeEach(async () => {
  timers = new VirtualClock(50_000);
  map = mapWith({ acme: ['s1', 0.1], bolt: ['s2', 0.1], corner: ['s1', 0.1], dune: ['s1', 0.1] });
  [answers, calls] = [{}, []];
  router = make();
  await router.refresh();
});

/** Moves a customer in the store only: the router still has the old map. */
const moved = (unit, server) => {
  Object.assign(map.units[unit], { server, epoch: map.units[unit].epoch + 1 });
  map.version++;
};

describe('the usual case', () => {
  it('asks the server of the customer, and never the map store', async () => {
    for (let i = 0; i < 20; i++) assert.equal((await read()).server, 's1');
    assert.equal(router.stats.fetches, 1, 'only the first map');
  });

  it('a new customer is looked up once; an unknown one is a 404', async () => {
    Object.assign(map, mapWith({ acme: ['s1', 0.1], newcomer: ['s3', 0.1] }), { version: 2 });
    assert.equal((await read({ tenant: 'newcomer' })).server, 's3');
    await refused('unknown_customer', () => read({ tenant: 'nobody' }));
    await refused('unknown_customer', () => read({ tenant: 'constructor' }));
  });

  it('an answer that is not a success is passed on, with the server that gave it', async () => {
    answers.s1 = [no(404, 'not_found')];
    const err = await refused('not_found', () => read());
    assert.deepEqual([err.status, err.server, calls.length], [404, 's1', 1]);
  });
});

describe('an old map', () => {
  it('the old server knows the way: one more call, and no map store', async () => {
    answers.s1 = [no(421, 'moved', { movedTo: { server: 's3', epoch: 2, own: true } })];
    for (const r of [read, write]) assert.equal((await r()).server, 's3');
    assert.deepEqual(calls, ['acme@1 s1', 'acme@2 s3', 'write acme@2 s3']);
    assert.deepEqual([router.stats.fetches, router.stats.redirects, router.onOwnServer(router.map.tenants.acme)], [1, 1, true]);
  });

  it('a write as well, because the server has done nothing', async () => {
    answers.s1 = [no(421, 'moved', { movedTo: { server: 's3', epoch: 2 } })];
    assert.equal((await write()).server, 's3');
    assert.deepEqual(calls, ['write acme@1 s1', 'write acme@2 s3']);
  });

  it('without an address, or with a strange one, the map store is asked', async () => {
    for (const movedTo of [undefined, { epoch: 2 }, { server: 's9', epoch: 2 }, { server: 's2', epoch: 1 }]) {
      router = make();
      await router.refresh();
      answers.s1 = [no(421, 'moved', { movedTo })];
      const before = structuredClone(map);
      moved('acme', 's3');
      assert.equal((await read()).server, 's3', JSON.stringify(movedTo));
      map = before;
    }
  });

  it('two moves behind: first the address, then the store', async () => {
    answers.s1 = [no(421, 'moved', { movedTo: { server: 's2', epoch: 2 } })];
    answers.s2 = [no(421, 'moved', { movedTo: { server: 's9', epoch: 3 } })];
    moved('acme', 's2');
    moved('acme', 's3');
    assert.equal((await write()).server, 's3');
  });

  it('gives up with a 503 when nobody hosts the customer', async () => {
    answers.s1 = [no(421, 'not_here')];
    const err = await refused('moving', () => write());
    assert.deepEqual([err.status, err.nothingDone, calls.length], [503, true, 3]);
  });

  it('a server that was closed for good is looked up in the store', async () => {
    answers.s1 = [new NotReached('s1')];
    moved('acme', 's3');
    assert.equal((await write()).server, 's3');
  });

  it('a map store that hangs holds a request for a moment only', async () => {
    router = make();
    await router.refresh();
    router.fetchMap = () => new Promise(() => {});
    answers.s1 = [no(421, 'not_here')];
    const at = timers.now();
    await refused('moving', () => read());
    assert.ok(timers.now() - at < 500);
  });

  it('a bad map, or none, leaves the last good one', async () => {
    const good = router.map;
    map = { ...mapWith({}), version: 9 };
    await router.refresh();
    router.fetchMap = async () => {
      throw new Error('down');
    };
    await router.refresh();
    assert.equal(router.map, good);
    assert.equal(router.stats.mapsRefused, 1);
  });

  it('a map that the check itself trips over is a bad map too, and is counted', async () => {
    const good = router.map;
    for (const broken of [{ tenants: { ...good.tenants, acme: {} } }, { units: { ...good.units, acme: null } }]) {
      router.fetchMap = async () => ({ ...good, ...broken, version: 9 });
      await router.refresh();
    }
    assert.deepEqual([router.map === good, router.stats.mapsRefused], [true, 2]);
  });

  it('many requests share one question', async () => {
    answers.s1 = [no(421, 'not_here')];
    moved('acme', 's3');
    const { fetchMap } = router;
    router.fetchMap = () => timers.sleep(5).then(fetchMap);
    await timers.settle(() => Promise.all(Array.from({ length: 10 }, () => router.forward({ tenant: 'acme', method: 'GET', path: '/totals', query: '', body: '', requestId: 'r', deadline: timers.now() + 1000 }))));
    assert.equal(router.stats.fetches, 2);
  });
});

describe('a customer who is being switched', () => {
  it('waits, and gets an answer from the new place', async () => {
    answers.s1 = [no(503, 'paused'), no(503, 'paused'), no(421, 'moved', { movedTo: { server: 's3', epoch: 2 } })];
    assert.equal((await write()).server, 's3');
    assert.deepEqual([calls.length, router.stats.held], [4, 1]);
  });

  it('but not for ever', async () => {
    answers.s1 = [no(503, 'paused')];
    const err = await refused('timeout', () => write({ ms: 100 }));
    assert.deepEqual([err.status, err.nothingDone, err.server], [504, true, 's1']);
  });
});

describe('failures', () => {
  it('a read whose connection breaks is repeated once, a write is not', async () => {
    answers.s1 = [new Broken('s1', 'reset'), ok({ n: 1 })];
    assert.deepEqual((await read()).body, { n: 1 });
    answers.s1 = [new Broken('s1', 'reset'), new Broken('s1', 'reset'), ok()];
    assert.equal((await refused('no_answer', () => read())).status, 502);
    calls = [];
    answers.s1 = [new Broken('s1', 'reset'), ok()];
    const err = await refused('no_answer', () => write());
    assert.deepEqual([err.status, err.nothingDone, calls.length], [502, false, 1]);
    assert.match(err.message, /same Idempotency-Key/);
  });

  it('after a timeout nothing is repeated, because there is no time left', async () => {
    answers.s1 = [new Broken('s1', 'timeout')];
    const err = await refused('no_answer', () => read());
    assert.deepEqual([err.status, err.server, calls.length], [504, 's1', 1], 'and the log can say which server it was');
  });

  it('a server that hangs opens the breaker, and calls that had no time left do not', async () => {
    answers.s1 = [new Broken('s1', 'timeout')];
    for (let i = 0; i < 20; i++) await refused('no_answer', () => write({ ms: 199 }));
    for (let i = 0; i < 5; i++) await refused('no_answer', () => write({ ms: 200 }));
    await refused('server_down', () => write());
    assert.equal(calls.length, 25);
  });

  it('a dead server: 503 at once, then without even asking, and the neighbours of other servers notice nothing', async () => {
    answers.s1 = [new NotReached('s1')];
    for (let i = 0; i < 5; i++) await refused('server_down', () => write());
    calls = [];
    const err = await refused('server_down', () => write());
    assert.deepEqual([err.status, err.more.retryAfter, err.server, calls.length], [503, 1, 's1', 0]);
    assert.equal((await read({ tenant: 'bolt' })).server, 's2');
    answers.s1 = [ok()];
    timers.runSync(timers.now() + 1000);
    assert.equal((await write()).server, 's1', 'the probe after the pause');
  });
});

describe('a customer who is split', () => {
  const split = () => {
    delete map.units.acme;
    map.tenants.acme = { plan: 'starter', units: ['acme/1', 'acme/2'], branches: { berlin: 0, rome: 1 } };
    for (const [unit, server] of [['acme/1', 's2'], ['acme/2', 's3']]) map.units[unit] = { tenant: 'acme', server, epoch: 2, copy: null, need: {}, gb: 1, movedAt: 0 };
    map.version++;
  };
  const total = (n) => ok({ invoices: n, cents: n });

  it('a branch goes to its part, a total to all of them', async () => {
    split();
    await router.refresh();
    answers.s2 = [total(3)];
    answers.s3 = [total(4)];
    assert.equal((await read()).server, 's2');
    assert.deepEqual(await ask('GET', '/totals'), { status: 200, body: { invoices: 7, cents: 7 }, server: 's2+s3' });
  });

  it('one part that does not answer makes the total fail: half a sum is worse than none', async () => {
    split();
    await router.refresh();
    answers.s2 = [total(3)];
    answers.s3 = [new NotReached('s3')];
    await refused('server_down', () => ask('GET', '/totals'));
  });

  it('a change of branch works within a part only', async () => {
    split();
    await router.refresh();
    const to = (branch) => ask('POST', '/invoices/berlin-1/move', { body: JSON.stringify({ branch }) });
    assert.equal((await to('berlin')).server, 's2');
    calls = [];
    assert.equal((await refused('two_places', () => to('rome'))).status, 409);
    assert.deepEqual(calls, []);
  });

  it('a customer who signs out while a request is on its way', async () => {
    answers.s1 = [no(421, 'not_here')];
    delete map.tenants.acme;
    delete map.units.acme;
    map.version++;
    await refused('unknown_customer', () => ask('GET', '/totals'));
    await refused('unknown_customer', () => write());
  });
});
