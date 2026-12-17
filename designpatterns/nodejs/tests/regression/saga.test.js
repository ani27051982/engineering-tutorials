// Regression: fixtures/regression/saga.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { Saga } from '../../microservices/saga/saga.js';

for (const c of loadFixture('saga').cases) {
  test(`saga: ${c.name}`, async () => {
    const saga = new Saga(
      c.steps.map((s) => ({
        name: s.name,
        action: () => {
          if (s.fail) throw new Error(`${s.name} failed`);
        },
        compensate: () => {},
      })),
    );
    const { status, log } = await saga.run({});
    assert.deepEqual({ status, log }, c.expected);
  });
}
