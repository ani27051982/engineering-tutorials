// Regression: fixtures/regression/chainofresponsibility.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import { defaultChain, InvalidAmountError } from '../../behavioral/chainofresponsibility/approval-chain.js';

const fixture = loadFixture('chainofresponsibility');

test('chainofresponsibility: chain order and limits match the fixture', () => {
  const handlers = [];
  for (let h = defaultChain(); h !== null; h = h.nextHandler()) handlers.push(h);
  assert.deepEqual(handlers.map((h) => h.name), fixture.order);
  assert.deepEqual(Object.fromEntries(handlers.map((h) => [h.name, h.limitCents])), fixture.limits);
});

for (const c of fixture.cases) {
  test(`chainofresponsibility: ${c.name}`, () => {
    let actual;
    try {
      const { approvedBy, path } = defaultChain().approve(c.inputs.amount_cents);
      actual = { approved_by: approvedBy, path };
    } catch (err) {
      if (!(err instanceof InvalidAmountError)) throw err;
      actual = ERROR;
    }
    assert.deepEqual(actual, c.expected);
  });
}
