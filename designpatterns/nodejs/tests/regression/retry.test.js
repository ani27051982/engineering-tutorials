// Regression: fixtures/regression/retry.json
// Outcomes past the end of the list count as failures (as in the reference).
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { retry, RetryExhaustedError } from '../../microservices/retry/retry.js';

for (const c of loadFixture('retry').cases) {
  test(`retry: ${c.name}`, async () => {
    const delays = [];
    let attempts = 0;
    let result;
    try {
      await retry(
        (attempt) => {
          attempts += 1;
          if (c.outcomes[attempt - 1] !== 'ok') throw new Error(`attempt ${attempt} failed`);
          return 'ok';
        },
        {
          maxAttempts: c.config.max_attempts,
          baseDelayMs: c.config.base_delay_ms,
          multiplier: c.config.multiplier,
          maxDelayMs: c.config.max_delay_ms,
          sleep: async (ms) => void delays.push(ms),
        },
      );
      result = 'ok';
    } catch (err) {
      assert.ok(err instanceof RetryExhaustedError);
      assert.equal(err.attempts, attempts);
      result = 'error';
    }
    assert.deepEqual({ result, attempts, delays_ms: delays }, c.expected);
  });
}
