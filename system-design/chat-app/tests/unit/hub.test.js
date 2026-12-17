/**
 * Unit tests for hub.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ConnectionHub } from '../../src/hub.js';

const sink = () => {
  const s = { events: [], closed: false, send: (e) => s.events.push(e), close: () => { s.closed = true; } };
  return s;
};

describe('ConnectionHub', () => {
  it('sends to every connected device of a user', () => {
    const hub = new ConnectionHub();
    const phone = sink();
    const laptop = sink();
    hub.connect('bob', 'phone', phone);
    hub.connect('bob', 'laptop', laptop);
    assert.equal(hub.send('bob', { event: 'x', data: 1 }), 2);
    assert.equal(hub.send('ana', { event: 'x', data: 1 }), 0);
    assert.equal(phone.events.length, 1);
    assert.deepEqual(hub.devices('bob'), ['laptop', 'phone']);
    assert.equal(hub.size, 2);
  });

  it('replaces and closes an older connection of the same device', () => {
    const hub = new ConnectionHub();
    const old = sink();
    const fresh = sink();
    hub.connect('bob', 'phone', old);
    hub.connect('bob', 'phone', fresh);
    assert.equal(old.closed, true);
    assert.equal(hub.size, 1);
    hub.send('bob', { event: 'x' });
    assert.equal(fresh.events.length, 1);
    assert.equal(old.events.length, 0);
  });

  it('drops a sink that throws and still reaches the others', () => {
    const hub = new ConnectionHub();
    const ok = sink();
    hub.connect('bob', 'dead', { send() { throw new Error('EPIPE'); }, close() {} });
    hub.connect('bob', 'ok', ok);
    assert.equal(hub.send('bob', { event: 'x' }), 1);
    assert.equal(hub.isConnected('bob', 'dead'), false);
    assert.equal(hub.isConnected('bob', 'ok'), true);
  });

  it('disconnects only the registered sink and closes all on shutdown', () => {
    const hub = new ConnectionHub();
    const a = sink();
    hub.connect('bob', 'phone', a);
    assert.equal(hub.disconnect('bob', 'phone', sink()), false);
    assert.equal(hub.disconnect('bob', 'phone', a), true);
    assert.equal(hub.isConnected('bob'), false);
    const b = sink();
    hub.connect('cara', 'phone', b);
    hub.closeAll();
    assert.equal(b.closed, true);
    assert.equal(hub.size, 0);
  });
});
