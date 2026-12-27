/**
 * Failure classification, fingerprints (stack hash), the schema and the
 * named fixes.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  BusinessError, classify, DownstreamUnavailableError, messageTemplate, SchemaError, stackHash, TimeoutError, topFrames,
} from '../../src/errors.js';
import { FIXES, orderEvents, validateOrderEvent } from '../../src/messages.js';

describe('classify', () => {
  it('maps each error to the route it takes', () => {
    assert.equal(classify(new SchemaError(['x'])), 'poison');
    assert.equal(classify(new DownstreamUnavailableError()), 'transient');
    assert.equal(classify(new DownstreamUnavailableError('busy', 'OVERLOADED')), 'transient');
    assert.equal(classify(new TimeoutError(1000)), 'transient');
    assert.equal(classify(new BusinessError('OUT_OF_STOCK', 'no')), 'semantic');
    assert.equal(classify(new TypeError('x is undefined')), 'unknown', 'a bug is not transient: retrying will not fix it');
    assert.equal(classify('a string'), 'unknown');
  });
});

describe('stackHash', () => {
  const bug = (order) => {
    try {
      return { [`f${order}`]: null }[`f${order}`].x;
    } catch (err) {
      return err;
    }
  };

  it('one bug gives one fingerprint, whatever the ids in the message', () => {
    assert.equal(messageTemplate("order ord-1a2b: item 'abc' at 42"), 'order ord-#: item ? at #');
    const a = new SchemaError(['items[0].quantity: required integer 1 to 1000']);
    const b = new SchemaError(['items[0].quantity: required integer 1 to 1000']);
    assert.equal(stackHash(a), stackHash(b));
    assert.match(stackHash(a), /^[0-9a-f]{8}$/);
    assert.equal(stackHash(bug(1)), stackHash(bug(2)), 'same code path, different data');
  });

  it('one producer bug has one fingerprint, however many items the order has', () => {
    const make = (n) => new SchemaError(validateOrderEvent({ ...orderEvents('ord-1')[0], items: Array.from({ length: n }, () => ({ sku: 'a', qty: 1 })) }));
    assert.equal(make(5).problems.length, 5);
    assert.equal(stackHash(make(5)), stackHash(make(1)));
    assert.notEqual(stackHash(new SchemaError(['seq: integer 1 to 3'])), stackHash(make(1)), 'another problem is another fingerprint');
  });

  it('different classes or code paths give different fingerprints', () => {
    assert.notEqual(stackHash(new SchemaError(['x'])), stackHash(new TypeError('x')));
    assert.notEqual(stackHash(new DownstreamUnavailableError()), stackHash(new TimeoutError(10)));
  });

  it('frames are function names only (no paths or line numbers)', () => {
    const frames = topFrames('Error: x\n    at validate (/a/b.js:1:2)\n    at async Processor.run (/c.js:3:4)\n    at /d.js:5:6');
    assert.deepEqual(frames, ['validate', 'Processor.run']);
  });
});

describe('schema and fixes', () => {
  it('valid events pass; qty instead of quantity is poison', () => {
    for (const e of orderEvents('ord-1')) assert.deepEqual(validateOrderEvent(e), []);
    const bad = { ...orderEvents('ord-1')[0], items: [{ sku: 'a', qty: 2 }] };
    assert.deepEqual(validateOrderEvent(bad), ['items[0].quantity: required integer 1 to 1000']);
    assert.ok(validateOrderEvent({ orderId: 'ord-1', type: 'OrderPaid', seq: 3, warehouse: 'w-0' }).includes('seq: does not match type'));
    assert.deepEqual(validateOrderEvent(null), ['body must be an object']);
  });

  it('the named fix repairs the payload and leaves valid ones alone', () => {
    const bad = { ...orderEvents('ord-1')[0], items: [{ sku: 'a', qty: '2' }] };
    const fixed = FIXES['rename-qty-to-quantity'](bad);
    assert.deepEqual(fixed.items, [{ sku: 'a', quantity: 2 }]);
    assert.deepEqual(validateOrderEvent(fixed), []);
    const good = orderEvents('ord-2')[0];
    assert.deepEqual(FIXES['rename-qty-to-quantity'](good), good);
    assert.equal(FIXES['default-warehouse']({ orderId: 'ord-3' }).warehouse, 'w-0');
  });
});
