/**
 * Schema evolution: compatibility checks, the registry, upcasters, and
 * readers that read older and newer versions.
 *
 * @author Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { EventBus } from '../../src/bus.js';
import { SimClock } from '../../src/clock.js';
import { makeEvent } from '../../src/events.js';
import {
  catalogueRegistry, catalogueUpcasters, checkCompatibility, EventReader, IncompatibleSchemaError, ORDER_PLACED, SchemaError, SchemaRegistry, validateData,
} from '../../src/schema.js';
import { Producer } from '../../src/services.js';

const v1London = { orderId: 'ord-1', customerId: 'c-1', restaurantId: 'r-1', city: 'London', items: [{ sku: 'a', qty: 1, price: 9.99 }], total: 9.99 };
const ev = (version, data) => makeEvent({ id: 'e-1', type: 'OrderPlaced', version, key: 'ord-1', correlationId: 'f', producer: 'order', orderVersion: 1, data });

test('adding optional fields with defaults is fully compatible', () => {
  const r = checkCompatibility([ORDER_PLACED.v1], ORDER_PLACED.v2, 'FULL_TRANSITIVE');
  assert.deepEqual(r, { compatible: true, problems: [] });
  assert.equal(checkCompatibility([ORDER_PLACED.v1, ORDER_PLACED.v2], ORDER_PLACED.v3, 'FULL_TRANSITIVE').compatible, true);
});

test('the breaking OrderPlaced v3 (total replaced by required totalCents) fails both directions', () => {
  const prev = [ORDER_PLACED.v1, ORDER_PLACED.v2];
  const b = checkCompatibility(prev, ORDER_PLACED.v3Breaking, 'BACKWARD');
  const f = checkCompatibility(prev, ORDER_PLACED.v3Breaking, 'FORWARD');
  assert.equal(b.compatible, false);
  assert.match(b.problems.join(), /new required field "totalCents" has no default/);
  assert.equal(f.compatible, false);
  assert.match(f.problems.join(), /required field "total" removed/);
});

test('a type change is incompatible in every direction', () => {
  for (const mode of ['BACKWARD', 'FORWARD', 'FULL']) {
    const r = checkCompatibility([ORDER_PLACED.v2], ORDER_PLACED.itemsAsString, mode);
    assert.equal(r.compatible, false, mode);
    assert.match(r.problems[0], /field "items" changed type from array to string/);
  }
});

test('a new required field without a default is forward but not backward compatible', () => {
  const next = { fields: { ...ORDER_PLACED.v2.fields, deliveryWindow: { type: 'string', required: true } } };
  assert.equal(checkCompatibility([ORDER_PLACED.v2], next, 'FORWARD').compatible, true);
  assert.equal(checkCompatibility([ORDER_PLACED.v2], next, 'BACKWARD').compatible, false);
});

test('transitive modes check every earlier version, not just the last', () => {
  const a = { fields: { x: { type: 'string', required: false } } };
  const b = { fields: {} };
  const c = { fields: { x: { type: 'number', required: false } } };
  assert.equal(checkCompatibility([a, b], c, 'FULL').compatible, true);
  assert.equal(checkCompatibility([a, b], c, 'FULL_TRANSITIVE').compatible, false);
  assert.equal(checkCompatibility([a, b], c, 'NONE').compatible, true);
  assert.throws(() => checkCompatibility([a], c, 'SIDEWAYS'), RangeError);
});

test('the registry rejects a breaking change and keeps the old latest version', () => {
  const r = catalogueRegistry('state', { orderPlacedVersions: 2 });
  assert.equal(r.latest('OrderPlaced'), 2);
  assert.throws(() => r.register('OrderPlaced', ORDER_PLACED.v3Breaking), (err) => {
    assert.ok(err instanceof IncompatibleSchemaError);
    assert.equal(err.subject, 'OrderPlaced');
    assert.ok(err.problems.length >= 2);
    return true;
  });
  assert.equal(r.latest('OrderPlaced'), 2);
  assert.equal(r.stats.rejected, 1);
  assert.equal(r.register('OrderPlaced', ORDER_PLACED.v3), 3);
});

test('mode NONE lets anything in (which is why it is not the default)', () => {
  const r = new SchemaRegistry();
  assert.equal(r.mode('X'), 'FULL_TRANSITIVE');
  r.setMode('OrderPlaced', 'NONE');
  r.register('OrderPlaced', ORDER_PLACED.v2);
  assert.equal(r.register('OrderPlaced', ORDER_PLACED.v3Breaking), 2);
});

test('validateData checks required fields and types as written', () => {
  assert.deepEqual(validateData(ORDER_PLACED.v1, v1London), []);
  assert.deepEqual(validateData(ORDER_PLACED.v1, { ...v1London, total: 'x' }), ['field "total" should be number']);
  assert.deepEqual(validateData(ORDER_PLACED.v1, { ...v1London, items: null }), ['missing required field "items"']);
});

test('the upcaster derives the currency from the city; defaults alone would say EUR for London', () => {
  const registry = catalogueRegistry('state');
  const up = new EventReader({ registry, upcasters: catalogueUpcasters(), reads: { OrderPlaced: 3 } });
  const plain = new EventReader({ registry, upcasters: null, reads: { OrderPlaced: 3 } });
  const a = up.read(ev(1, v1London));
  const b = plain.read(ev(1, v1London));
  assert.equal(a.currency, 'GBP');
  assert.equal(a.totalCents, 999);
  assert.equal(b.currency, 'EUR');
  assert.equal(b.totalCents, null);
  assert.equal(up.stats.upcast, 1);
});

test('an old reader reads a newer event and ignores the new fields', () => {
  const registry = catalogueRegistry('state');
  const reader = new EventReader({ registry, reads: { OrderPlaced: 1 } });
  const d = reader.read(ev(3, { ...v1London, currency: 'GBP', promoCode: null, totalCents: 999 }));
  assert.deepEqual(Object.keys(d).sort(), ['city', 'customerId', 'items', 'orderId', 'restaurantId', 'total']);
  assert.equal(reader.stats.forward, 1);
});

test('reading the breaking v3 throws SchemaError (a poison event for every reader)', () => {
  const registry = catalogueRegistry('state');
  const reader = new EventReader({ registry, upcasters: catalogueUpcasters(), reads: { OrderPlaced: 2 } });
  const data = { ...v1London, currency: 'GBP', totalCents: 999 };
  delete data.total;
  assert.throws(() => reader.read(ev(3, data)), (err) => err instanceof SchemaError && /missing required field "total"/.test(err.message));
  assert.equal(reader.stats.failed, 1);
});

test('a producer refuses to publish data that does not match its schema', () => {
  const bus = new EventBus({ clock: new SimClock() });
  bus.createTopic('orders', 1);
  const p = new Producer({ bus, registry: catalogueRegistry('state'), name: 'order' });
  assert.throws(() => p.publish(ev(2, { ...v1London, items: null })), SchemaError);
  assert.equal(bus.endOffset('orders', 0), 0);
  assert.equal(p.stats.rejected, 1);
  p.publish(ev(2, v1London));
  assert.equal(bus.endOffset('orders', 0), 1);
});
