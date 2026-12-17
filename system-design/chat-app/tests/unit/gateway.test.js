/**
 * Unit tests for the session registry, gateways and the router.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Gateway, Router, SessionRegistry } from '../../src/gateway.js';

const sink = (events = []) => ({ events, send: (e) => events.push(e), close() { this.closed = true; } });

function cluster(ids = ['g0', 'g1', 'g2']) {
  const registry = new SessionRegistry();
  const gateways = new Map(ids.map((id) => [id, new Gateway(id, { registry })]));
  return { registry, gateways, router: new Router({ registry, gateways }) };
}

describe('SessionRegistry', () => {
  it('tracks where each device is and refuses a stale unregister', () => {
    const r = new SessionRegistry();
    const s1 = r.register('ana', 'phone', 'g0');
    const s2 = r.register('ana', 'phone', 'g1'); // reconnected elsewhere
    assert.ok(s2 > s1);
    assert.equal(r.unregister('ana', 'phone', s1), false, 'the old connection closing late changes nothing');
    assert.deepEqual(r.lookup('ana'), [{ device: 'phone', gateway: 'g1', session: s2 }]);
    assert.equal(r.unregister('ana', 'phone', s2), true);
    assert.equal(r.size, 0);
  });

  it('drops every session of a dead gateway', () => {
    const r = new SessionRegistry();
    r.register('ana', 'phone', 'g0');
    r.register('ana', 'laptop', 'g1');
    r.register('bob', 'phone', 'g1');
    assert.equal(r.dropGateway('g1'), 2);
    assert.deepEqual(r.lookup('ana').map((s) => s.device), ['phone']);
    assert.deepEqual(r.lookup('bob'), []);
    assert.equal(r.countOn('g0'), 1);
  });
});

describe('Router and gateways', () => {
  it('sends one RPC per gateway, not one per device, and skips the sending device', () => {
    const { gateways, router } = cluster();
    const sinks = {};
    const place = { ana: 'g0', bob: 'g1', cara: 'g1', dan: 'g1', eve: 'g2' };
    for (const [u, g] of Object.entries(place)) gateways.get(g).connect(u, 'phone', (sinks[u] = sink()));
    gateways.get('g2').connect('ana', 'laptop', (sinks.anaLaptop = sink()));
    const r = router.route(['ana', 'bob', 'cara', 'dan', 'eve', 'zed'], { event: 'message', data: 1 }, { exclude: { user: 'ana', device: 'phone' } });
    assert.equal(r.rpcs, 2, 'g1 (bob, cara, dan) and g2 (eve, ana laptop)');
    assert.equal(r.delivered, 5);
    assert.deepEqual(r.offlineUsers, ['zed']);
    assert.equal(sinks.ana.events.length, 0);
    assert.equal(sinks.anaLaptop.events.length, 1, 'the sender\'s other devices get it');
  });

  it('counts pushes to a dead gateway as failed until the health check drops it', () => {
    const { registry, gateways, router } = cluster();
    gateways.get('g0').connect('ana', 'phone', sink());
    gateways.get('g1').connect('bob', 'phone', sink());
    const lost = gateways.get('g1').crash();
    assert.deepEqual(lost, [{ user: 'bob', device: 'phone' }]);
    assert.equal(registry.countOn('g1'), 1, 'a dead process cannot clean the registry');
    const during = router.route(['ana', 'bob'], { event: 'message' });
    assert.deepEqual([during.delivered, during.failed], [1, 1]);
    registry.dropGateway('g1');
    const after = router.route(['ana', 'bob'], { event: 'message' });
    assert.deepEqual([after.delivered, after.failed, after.offlineUsers], [1, 0, ['bob']]);
    assert.throws(() => gateways.get('g1').connect('bob', 'phone', sink()), /down/);
    gateways.get('g1').restart();
    gateways.get('g1').connect('bob', 'phone', sink());
    assert.equal(router.route(['bob'], { event: 'message' }).delivered, 1);
  });

  it('a reconnect on the same gateway closes the old connection and keeps the new one registered', () => {
    const { registry, gateways } = cluster(['g0']);
    const g = gateways.get('g0');
    const old = sink();
    const s1 = g.connect('ana', 'phone', old);
    const s2 = g.connect('ana', 'phone', sink());
    assert.equal(old.closed, true);
    assert.equal(g.disconnect('ana', 'phone', s1), false);
    assert.equal(registry.lookup('ana')[0].session, s2);
    assert.equal(g.size, 1);
  });

  it('drops a sink that throws without failing the rest of the batch', () => {
    const { gateways } = cluster(['g0']);
    const g = gateways.get('g0');
    g.connect('ana', 'phone', { send() { throw new Error('socket gone'); }, close() {} });
    const bob = sink();
    g.connect('bob', 'phone', bob);
    assert.deepEqual(g.deliver([{ user: 'ana', device: 'phone' }, { user: 'bob', device: 'phone' }], { event: 'x' }), { delivered: 1, missing: 1 });
    assert.equal(g.size, 1);
  });
});
