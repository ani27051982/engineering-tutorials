// Regression: fixtures/regression/timeout.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import {
  CallTimeoutError,
  Deadline,
  DeadlineExceededError,
  ManualClock,
  SimulatedDownstream,
} from '../../microservices/timeout/timeout.js';

for (const c of loadFixture('timeout').cases) {
  test(`timeout: ${c.name}`, async () => {
    const clock = new ManualClock();
    const deadline = new Deadline(clock.now, c.budget_ms);
    const actual = [];
    for (const call of c.calls) {
      const downstream = new SimulatedDownstream(clock, call.duration_ms, call.service);
      let given = 0;
      let result;
      try {
        await deadline.call((t) => {
          given = t;
          return downstream.call(t);
        }, call.timeout_ms);
        result = 'ok';
      } catch (err) {
        if (err instanceof CallTimeoutError) result = 'timeout';
        else if (err instanceof DeadlineExceededError) result = 'skipped';
        else throw err;
      }
      actual.push({ result, timeout_ms: given, remaining_ms: deadline.remainingMs() });
    }
    assert.deepEqual(actual, c.expected);
  });
}
