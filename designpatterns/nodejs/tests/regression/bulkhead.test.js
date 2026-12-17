// Regression: fixtures/regression/bulkhead.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { BulkheadRegistry } from '../../microservices/bulkhead/bulkhead.js';

function apply(registry, [op, name, ...args]) {
  if (op === 'register') {
    registry.register(name, ...args);
    return null;
  }
  const b = registry.get(name);
  switch (op) {
    case 'acquire': return b.acquire(args[0]);
    case 'release': return b.release(args[0]);
    case 'active': return b.activeCount;
    case 'queued': return b.queuedCount;
    case 'rejected': return b.rejectedCount;
    case 'saturated': return b.isSaturated;
    default: throw new Error(`unknown op ${op}`);
  }
}

for (const c of loadFixture('bulkhead').cases) {
  test(`bulkhead: ${c.name}`, () => {
    const registry = new BulkheadRegistry();
    const actual = c.ops.map((op) => {
      try {
        return apply(registry, op);
      } catch {
        return ERROR;
      }
    });
    assert.deepEqual(actual, c.expected);
  });
}
