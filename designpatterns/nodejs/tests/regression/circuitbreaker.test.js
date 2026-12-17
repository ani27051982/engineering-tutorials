// Regression: fixtures/regression/circuitbreaker.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { CircuitBreaker, CircuitOpenError } from '../../microservices/circuitbreaker/circuit-breaker.js';

for (const c of loadFixture('circuitbreaker').cases) {
  test(`circuit breaker: ${c.name}`, async () => {
    let now = 0;
    const breaker = new CircuitBreaker({ failureThreshold: c.failure_threshold, resetTimeoutMs: c.reset_timeout_ms, now: () => now });
    const actual = [];
    for (const step of c.steps) {
      now = step.t;
      let result;
      try {
        await breaker.call(() => {
          if (step.outcome === 'failure') throw new Error('backend failure');
          return 'ok';
        });
        result = 'ok';
      } catch (err) {
        result = err instanceof CircuitOpenError ? 'rejected' : 'error';
      }
      actual.push({ result, state: breaker.state });
    }
    assert.deepEqual(actual, c.expected);
  });
}
