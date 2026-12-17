// Integration: the approval chain walked with the iterator pattern's iterators.
// The chain only exposes nextHandler(); the handlers are collected into an
// array and walked with ForwardIterator / FilterIterator. The first handler
// the filter yields must be the one the chain itself picks.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { defaultChain, REJECTED } from '../../behavioral/chainofresponsibility/approval-chain.js';
import { ForwardIterator, FilterIterator } from '../../behavioral/iterator/playlist.js';

function handlersOf(head) {
  const out = [];
  for (let h = head; h !== null; h = h.nextHandler()) out.push(h);
  return out;
}

for (const amount of [0, 99_999, 100_000, 100_001, 499_999, 500_001, 2_000_000, 2_000_001]) {
  test(`filter iterator agrees with the chain for ${amount} cents`, () => {
    const head = defaultChain();
    const capable = new FilterIterator(new ForwardIterator(handlersOf(head)), (h) => h.canApprove(amount));
    const expected = capable.hasNext() ? capable.next().name : REJECTED;
    assert.equal(head.approve(amount).approvedBy, expected);
  });
}

test('a forward iterator reproduces the path the chain walked', () => {
  const head = defaultChain();
  const amount = 300_000;
  const walked = [];
  const it = new ForwardIterator(handlersOf(head));
  while (it.hasNext()) {
    const h = it.next();
    walked.push(h.name);
    if (h.canApprove(amount)) break;
  }
  assert.deepEqual(walked, head.approve(amount).path);
});

test('an audit report lists who may sign each claim of a batch', () => {
  const head = defaultChain();
  const report = {};
  for (const amount of new ForwardIterator([50_000, 750_000, 3_000_000])) {
    const signers = new FilterIterator(new ForwardIterator(handlersOf(head)), (h) => h.canApprove(amount));
    report[amount] = [...signers].map((h) => h.name);
  }
  assert.deepEqual(report, { 50000: ['TeamLead', 'Manager', 'Director'], 750000: ['Director'], 3000000: [] });
});
