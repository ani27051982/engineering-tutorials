/**
 * Gateways: the connection registry and its epochs (fencing), handshake
 * budgets, the load balancer, crashes, leases, drains, and reconnect
 * backoff policies; and the allow-list logger.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { POLICIES, reconnectDelay } from '../../src/backoff.js';
import { mulberry32, SimClock } from '../../src/clock.js';
import { ConnectionRegistry, GatewayCluster } from '../../src/gateway.js';
import { ALLOWED_FIELDS, createLogger, idFrom, MemorySink, scrub } from '../../src/log.js';

describe('ConnectionRegistry', () => {
  it('every registration gets a higher epoch; only the holder of the current epoch can unregister', () => {
    const r = new ConnectionRegistry();
    const e1 = r.register('d.00000001', 'gw-0');
    const e2 = r.register('d.00000001', 'gw-1');
    assert.equal(e2, e1 + 1);
    assert.equal(r.unregister('d.00000001', 'gw-0', e1), false);
    assert.equal(r.lookup('d.00000001').gatewayId, 'gw-1');
    assert.equal(r.unregister('d.00000001', 'gw-1', e2), true);
    assert.equal(r.lookup('d.00000001'), null);
  });

  it('a lease expiry drops every device of that gateway', () => {
    const r = new ConnectionRegistry();
    r.register('a.00000001', 'gw-0');
    r.register('b.00000001', 'gw-0');
    r.register('c.00000001', 'gw-1');
    assert.equal(r.dropGateway('gw-0'), 2);
    assert.equal(r.size, 1);
  });
});

describe('GatewayCluster', () => {
  it('routes to the gateway that holds the connection; a crash drops them, the lease clears the registry later', () => {
    const clock = new SimClock(0);
    const c = new GatewayCluster({ count: 3, clock, leaseMs: 10_000 });
    const closed = [];
    const r = c.connect('d.00000001', { onClose: (why) => closed.push(why) });
    assert.equal(c.route('d.00000001').gatewayId, r.gatewayId);
    c.crash(r.gatewayId);
    assert.deepEqual(closed, ['gateway-crash']);
    assert.equal(c.route('d.00000001'), null, 'a dead gateway is never a route');
    assert.ok(c.registry.lookup('d.00000001'), 'the registry still has the stale entry until the lease runs out');
    clock.run(10_000);
    assert.equal(c.registry.lookup('d.00000001'), null);
  });

  it('a saturated handshake budget refuses connections; refusals still cost', () => {
    const clock = new SimClock(0);
    const c = new GatewayCluster({ count: 1, clock, acceptPerSec: 10, rejectCost: 0.5 });
    let ok = 0;
    for (let i = 0; i < 30; i++) if (c.connect(`d${i}.${String(i).padStart(8, '0')}`, {}).ok) ok++;
    assert.equal(ok, 10);
    clock.run(1000);
    let after = 0;
    for (let i = 30; i < 60; i++) if (c.connect(`d${i}.${String(i).padStart(8, '0')}`, {}).ok) after++;
    assert.ok(after < 10, `the debt from refusals eats the next second's budget (${after} accepted)`);
  });

  it('two random choices spread connections evenly; a drain moves some to new gateways', () => {
    const clock = new SimClock(0);
    const c = new GatewayCluster({ count: 4, clock });
    for (let i = 0; i < 4000; i++) c.connect(`d${i}.${i.toString(16).padStart(8, '0')}`, {});
    const load = Object.values(c.load());
    assert.ok(Math.max(...load) - Math.min(...load) < 40, `load ${load}`);
    c.addGateway();
    const moved = c.drain('gw-0', 0.2);
    assert.equal(moved.length, Math.floor(load[0] * 0.2));
    for (const x of moved) c.connect(x.deviceId, {});
    assert.ok(c.load()['gw-4'] > 0);
  });
});

describe('reconnect backoff', () => {
  it('fixed is constant, exponential doubles to the cap, full jitter stays within [0, exponential)', () => {
    const r = mulberry32(1);
    assert.deepEqual([0, 1, 2, 3].map((a) => reconnectDelay('fixed', a, r)), [1000, 1000, 1000, 1000]);
    assert.deepEqual([0, 1, 2, 10].map((a) => reconnectDelay('exponential', a, r)), [1000, 2000, 4000, 30_000]);
    for (let a = 0; a < 10; a++) {
      const d = reconnectDelay('full-jitter', a, r);
      assert.ok(d >= 0 && d < Math.min(30_000, 1000 * 2 ** a));
    }
    assert.deepEqual(POLICIES, ['fixed', 'exponential', 'full-jitter']);
    assert.throws(() => reconnectDelay('linear', 0, r), RangeError);
  });
});

describe('logs', () => {
  it('only allow-listed scalar fields are written: message text, bodies and keys never are', () => {
    const sink = new MemorySink();
    const log = createLogger({ sink: sink.sink });
    log.info('send', { requestId: 'r-1', conversationId: 'dm:a:b', seq: 4, text: 'secret plan', body: 'base64...', key: 'k', caption: 'x', devices: [{ deviceId: 'b.00000001' }] });
    const [line] = sink.parsed();
    assert.equal(line.requestId, 'r-1');
    assert.equal(line.seq, 4);
    for (const f of ['text', 'body', 'key', 'caption', 'devices']) assert.equal(line[f], undefined);
    assert.equal(line.droppedFields, 5);
    for (const f of ['text', 'body', 'own', 'shared', 'caption', 'key', 'media', 'token']) assert.equal(ALLOWED_FIELDS.has(f), false);
  });

  it('long strings are dropped too, and a bad request id header is replaced', () => {
    assert.deepEqual(scrub({ reason: 'x'.repeat(200) }), [{}, 1]);
    assert.equal(idFrom('abc-123'), 'abc-123');
    assert.notEqual(idFrom('bad\nid'), 'bad\nid');
  });
});
