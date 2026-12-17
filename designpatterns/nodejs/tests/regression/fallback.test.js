// Regression: fixtures/regression/fallback.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { FallbackChain, NoFallbackLeftError } from '../../microservices/fallback/fallback.js';

for (const c of loadFixture('fallback').cases) {
  test(`fallback: ${c.name}`, async () => {
    let current;
    const primary = () => {
      if (current.primary !== 'ok') throw new Error('engine down');
      return current.value;
    };
    const chain = new FallbackChain(primary, c.default === null ? null : () => c.default);
    const actual = [];
    for (const request of c.requests) {
      current = request;
      try {
        actual.push(await chain.get(request.key));
      } catch (err) {
        assert.ok(err instanceof NoFallbackLeftError);
        actual.push(ERROR);
      }
    }
    assert.deepEqual(actual, c.expected);
  });
}
