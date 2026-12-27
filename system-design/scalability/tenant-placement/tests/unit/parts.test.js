/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import http from 'node:http';
import { describe, it } from 'node:test';
import { Readable } from 'node:stream';
import { VirtualClock, realTimers } from '../../src/clock.js';
import { Refused } from '../../src/errors.js';
import { readBody } from '../../src/gateway.js';
import { listen } from '../../src/http.js';
import { signCommand } from '../../src/keys.js';
import { jsonLogger } from '../../src/log.js';
import { Metrics } from '../../src/metrics.js';
import { HttpNet, MemoryNet, answerOf, raise } from '../../src/net.js';
import { refused, steppedTime, world } from '../helpers.js';

const invoice = (customer = 'Mia') => ({ branch: 'main', customer, cents: 100 });

describe('the front door', () => {
  it('a request id is kept if it is well formed, and replaced if not', async () => {
    const { ask, go, platform } = await world();
    platform.signUp('acme', { server: 's1' });
    const id = async (header) => (await go(() => ask('acme', 'GET', '/totals', { headers: { 'x-request-id': header } }))).headers['x-request-id'];
    assert.equal(await id('abc-1'), 'abc-1');
    assert.match(await id('a\nb'), /^[0-9a-f-]{36}$/);
    assert.match(await id(undefined), /^[0-9a-f-]{36}$/);
  });

  it('limits follow the place: more on an own server', async () => {
    const plans = { starter: { shared: { rate: 1, burst: 2 }, own: { rate: 1, burst: 5 } } };
    const { ask, go, platform, gateway } = await world({ gateway: { plans } });
    const own = await go(() => platform.startServer({ zone: 'a', kind: 'own', size: 'S' }));
    platform.signUp('acme', { server: 's1' });
    platform.signUp('bolt', { server: own });
    await go(() => gateway.router.refresh());
    const answers = async (who) => (await go(() => Promise.all(Array.from({ length: 6 }, () => ask(who, 'GET', '/totals'))))).map((a) => a.status);
    assert.deepEqual([await answers('acme'), await answers('bolt')], [[200, 200, 429, 429, 429, 429], [200, 200, 200, 200, 200, 429]]);
    assert.ok(platform.meter.recentCpu('acme', 60_000) > platform.meter.recentCpu('bolt', 60_000) * 0.9, 'what was refused is counted as wanted');
  });

  it('a bad key, and an error of our own that tells the client nothing', async () => {
    const lines = [];
    const { ask, go, platform, gateway } = await world({ log: (msg, f) => lines.push({ msg, ...f }) });
    platform.signUp('acme', { server: 's1' });
    assert.equal((await go(() => ask('acme', 'POST', '/invoices', { body: invoice(), key: 'a b' }))).status, 400);
    gateway.router.forward = async () => {
      throw new Error('password is 1234');
    };
    const a = await go(() => ask('acme', 'GET', '/totals'));
    assert.deepEqual([a.status, a.body], [500, { error: 'internal', message: 'something went wrong here' }]);
    assert.ok(lines.some((l) => l.msg === 'error' && l.error === 'password is 1234' && l.requestId === 'r-1'));
  });

  it('a body is read up to the limit', async () => {
    assert.equal(await readBody(Readable.from([Buffer.from('ab'), Buffer.from('ü')]), 4), 'abü');
    await refused('too_large', () => readBody(Readable.from([Buffer.alloc(3), Buffer.alloc(3)]), 5));
  });

  it('a body that breaks off is no error of ours, and one that never ends is not waited for', async () => {
    const lines = [];
    const { platform, gateway, go, timers } = await world({ log: (msg) => lines.push(msg) });
    platform.signUp('acme', { server: 's1' });
    await go(() => gateway.router.refresh());
    const send = (body) => go(() => gateway.handle({ method: 'POST', path: '/invoices', headers: { authorization: `Bearer ${platform.login('acme')}` }, body }));
    async function* cut() {
      yield Buffer.from('{');
      throw new Error('aborted');
    }
    async function* slow() {
      yield Buffer.from('{');
      await new Promise(() => {});
    }
    const answers = [await send(cut()), await send(slow())];
    assert.deepEqual(answers.map((a) => [a.status, a.body.error]), [[400, 'aborted'], [408, 'slow_body']]);
    assert.equal(timers.now(), 2000);
    assert.ok(!lines.includes('error'));
  });
});

describe('a server', () => {
  const start = async (server = {}) => {
    const w = await world({ server });
    w.platform.signUp('acme', { server: 's1' });
    w.platform.signUp('bolt', { server: 's1' });
    await w.go(() => w.gateway.router.refresh());
    return w;
  };

  it('refuses a customer whose line is full, and serves the others', async () => {
    const { ask, go, platform } = await start({ queue: { maxRunning: 1, maxQueued: 2 } });
    const [acme, bolt] = await go(() => Promise.all([Promise.all(Array.from({ length: 6 }, () => ask('acme', 'GET', '/totals'))), ask('bolt', 'GET', '/totals')]));
    assert.deepEqual([acme.map((a) => a.status), bolt.status], [[200, 200, 200, 429, 429, 429], 200]);
    assert.deepEqual([acme[5].body.error, acme[5].headers['retry-after'], platform.servers.get('s1').refusals.tenant_busy], ['tenant_busy', '1', 3]);
  });

  it('and everybody when it is overloaded as a whole', async () => {
    const { ask, go, platform } = await start({ workers: 1, queue: { maxWaiting: 1 } });
    const wanted = () => platform.meter.recentCpu('acme', 60_000);
    assert.equal((await go(() => ask('acme', 'GET', '/totals'))).status, 200);
    const one = wanted();
    const all = await go(() => Promise.all(['acme', 'bolt', 'acme'].map((t) => ask(t, 'GET', '/totals'))));
    assert.deepEqual(all.map((a) => a.status), [200, 200, 503]);
    assert.ok(Math.abs(wanted() - 3 * one) < 1e-12, 'two were served, and the refused one counts as well');
  });

  it('does not begin work that nobody waits for', async () => {
    const { ask, go, platform } = await world({ server: { workMs: { create: 100, totals: 1 }, workers: 1, queue: { maxQueued: 40 } }, gateway: { timeoutMs: 250 } });
    platform.signUp('acme', { server: 's1' });
    const server = platform.servers.get('s1');
    const began = [];
    const { sleep } = server.timers;
    server.timers = { now: () => platform.timers.now(), sleep: (ms) => began.push(platform.timers.now()) && sleep.call(platform.timers, ms) };
    const all = await go(() => Promise.all([1, 2, 3, 4, 5, 6].map((n) => ask('acme', 'POST', '/invoices', { body: invoice(`c${n}`) }))));
    assert.deepEqual(all.map((a) => a.status), [201, 201, 504, 504, 504, 504]);
    await platform.timers.run();
    assert.equal(server.db.rows, 2, 'two answers, two rows');
    assert.deepEqual(began, [1, 101, 201], 'the third was begun in time and finished too late; the others were not begun');
    assert.equal(Math.round(platform.meter.recentCpu('acme', 60_000, 1) * 60_000), 600, 'all six were wanted, 100 ms each');
  });

  it('dies: who waits gets no answer, what was committed stays', async () => {
    const { go, ask, platform, timers } = await start({ workers: 1 });
    const writes = await go(async () => {
      const all = Promise.all([1, 2, 3].map((n) => ask('acme', 'POST', '/invoices', { body: invoice(`c${n}`), key: `k${n}` })));
      await timers.sleep(3.5); // the first is committed and its answer on the way, the second is being worked on
      platform.servers.get('s1').crash();
      return all;
    });
    assert.deepEqual(writes.map((a) => a.status), [502, 502, 502]);
    assert.equal(platform.servers.get('s1').db.rows, 1);
    assert.equal((await go(() => ask('acme', 'GET', '/totals'))).status, 503);
    platform.servers.get('s1').restart();
    const again = await go(() => Promise.all([1, 2, 3].map((n) => ask('acme', 'POST', '/invoices', { body: invoice(`c${n}`), key: `k${n}` }))));
    assert.deepEqual(again.map((a) => a.status), [200, 201, 201]);
    assert.equal(platform.servers.get('s1').db.rows, 3);
  });

  it('takes commands from the mover only', async () => {
    const { platform } = await start();
    const server = platform.servers.get('s1');
    const command = { server: 's1', time: 0, name: 'fence', args: { unit: 'acme', tenant: 'acme', token: [1, 1, 1] } };
    await refused('unsigned', () => server.control(command));
    await refused('unsigned', () => server.control(signCommand(platform.keys.hop, command))); // the router's key does not fence anybody
    assert.equal(server.db.stateOf('acme'), 'open');
  });
});

describe('the ways to a server', () => {
  it('in memory: a dead server is not reached, one that dies in between says nothing', async () => {
    const timers = new VirtualClock();
    const server = { up: true, life: 0, handle: async () => (await timers.sleep(5), { status: 200, body: {} }), control: () => ({ n: 1 }) };
    const net = new MemoryNet({ servers: new Map([['s1', server]]), timers, controlKey: 'c' });
    assert.equal((await timers.settle(() => net.call('s1', {}, 100))).status, 200);
    assert.deepEqual(await timers.settle(() => net.command('s1', 'x', {})), { n: 1 });
    timers.after(3, () => server.life++);
    assert.equal((await timers.settle(() => net.call('s1', {}, 100).catch((e) => e))).nothingDone, false);
    assert.equal((await timers.settle(() => net.call('s1', {}, 2).catch((e) => e))).timedOut, true);
    server.up = false;
    assert.equal((await timers.settle(() => net.call('s1', {}, 100).catch((e) => e))).nothingDone, true);
    assert.equal((await timers.settle(() => net.call('s9', {}, 100).catch((e) => e))).nothingDone, true);
  });

  it('refusals cross the network and stay refusals; bugs do not become answers', async () => {
    const crossed = JSON.parse(JSON.stringify(answerOf(new Refused(409, 'x', 'no', { retryAfter: 3 }))));
    const err = await refused('x', () => raise(crossed, 's1'));
    assert.deepEqual([err.status, err.message, err.more, err.server], [409, 'no', { retryAfter: 3 }, 's1']);
    assert.equal(raise({ status: 200 }).status, 200);
    assert.throws(() => answerOf(new TypeError('bug')), TypeError);
  });

  it('over HTTP: refused, reset, cut off and silent', async () => {
    const paths = { cut: (res) => (res.writeHead(200, { 'content-length': 100 }), res.write('{"a":'), setImmediate(() => res.destroy())), reset: (res) => res.destroy(), good: (res) => res.end('{"status":200}'), refusal: (res) => res.end('{"status":409,"body":{"error":"no"},"nothingDone":true}'), silent: () => {} };
    let way = 'good';
    const door = await listen(http.createServer((req, res) => paths[way](res)));
    // Port 1 is never open here, so the connection is refused.
    const net = new HttpNet({ ports: new Map([['s1', door.port], ['s2', 1]]), timers: steppedTime(), controlKey: 'c' });
    try {
      assert.equal((await net.call('s1', {}, 1000)).status, 200);
      way = 'refusal';
      await refused('no', () => net.command('s1', 'x', {}));
      for (way of ['reset', 'cut']) assert.equal((await net.call('s1', {}, 1000).catch((e) => e)).nothingDone, false, way);
      for (const id of ['s2', 's3']) assert.equal((await net.call(id, {}, 1000).catch((e) => e)).nothingDone, true, id);
      way = 'silent';
      net.timers = realTimers;
      assert.equal((await net.call('s1', {}, 5).catch((e) => e)).timedOut, true);
    } finally {
      await door.close();
    }
  });

  it('a port that is taken is an error', async () => {
    const door = await listen(http.createServer());
    await assert.rejects(listen(http.createServer(), door.port), /EADDRINUSE/);
    await door.close();
  });
});

describe('what can be seen', () => {
  it('metrics in the text format', () => {
    const m = new Metrics();
    m.count('a_total', 'Things.', { x: 1 });
    m.count('a_total', 'Things.', { x: 1 });
    m.time('b_seconds', 'Time.', {}, 0.02);
    m.time('b_seconds', 'Time.', {}, 9);
    m.onDemand('c', 'gauge', 'Now.', () => [[{}, 5]]);
    const text = m.render();
    for (const line of ['# TYPE a_total counter', 'a_total{x="1"} 2', 'b_seconds_bucket{le="0.01"} 0', 'b_seconds_bucket{le="0.025"} 1', 'b_seconds_bucket{le="+Inf"} 2', 'b_seconds_sum 9.02', 'b_seconds_count 2', '# HELP c Now.', 'c 5']) assert.ok(text.includes(`${line}\n`), line);
  });

  it('logs are one JSON object per line', () => {
    const lines = [];
    jsonLogger((l) => lines.push(l), () => 0)('hello', { a: 1 });
    assert.deepEqual(lines.map(JSON.parse), [{ ts: '1970-01-01T00:00:00.000Z', service: 'tenant-placement', msg: 'hello', a: 1 }]);
  });
});
