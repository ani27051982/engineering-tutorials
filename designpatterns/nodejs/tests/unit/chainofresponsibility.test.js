// Unit tests: behavioral/chainofresponsibility
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  REJECTED, Approver, TeamLead, Manager, Director, InvalidAmountError, defaultChain,
} from '../../behavioral/chainofresponsibility/approval-chain.js';

test('default chain is TeamLead -> Manager -> Director with the documented limits', () => {
  const seen = [];
  for (let h = defaultChain(); h !== null; h = h.nextHandler()) seen.push([h.name, h.limitCents]);
  assert.deepEqual(seen, [['TeamLead', 100_000], ['Manager', 500_000], ['Director', 2_000_000]]);
});

for (const [amount, approver, path] of [
  [0, 'TeamLead', ['TeamLead']],
  [100_000, 'TeamLead', ['TeamLead']],
  [100_001, 'Manager', ['TeamLead', 'Manager']],
  [500_000, 'Manager', ['TeamLead', 'Manager']],
  [2_000_000, 'Director', ['TeamLead', 'Manager', 'Director']],
]) {
  test(`${amount} cents is approved by ${approver} (inclusive limits)`, () => {
    assert.deepEqual(defaultChain().approve(amount), { approvedBy: approver, path });
  });
}

test('an amount over every limit is rejected with the full path', () => {
  assert.deepEqual(defaultChain().approve(2_000_001), {
    approvedBy: REJECTED, path: ['TeamLead', 'Manager', 'Director'],
  });
});

test('negative or non-integer amounts are rejected', () => {
  assert.throws(() => defaultChain().approve(-1), InvalidAmountError);
  assert.throws(() => new Director().approve(-500), RangeError);
  assert.throws(() => defaultChain().approve(1.5), InvalidAmountError);
});

test('the walk can start in the middle of the chain', () => {
  const head = new TeamLead();
  const manager = head.setNext(new Manager());
  manager.setNext(new Director());
  assert.deepEqual(manager.approve(50).path, ['Manager']);
});

test('a single handler rejects above its limit', () => {
  assert.deepEqual(new TeamLead().approve(100_001), { approvedBy: REJECTED, path: ['TeamLead'] });
});

test('setNext returns the successor for fluent building', () => {
  const director = new Director();
  assert.equal(new TeamLead().setNext(new Manager()).setNext(director), director);
});

test('one handler can override its rule without touching the others', () => {
  class FrozenManager extends Manager {
    canApprove() {
      return false;
    }
  }
  const head = new TeamLead();
  head.setNext(new FrozenManager()).setNext(new Director());
  assert.equal(head.approve(200_000).approvedBy, 'Director');
  assert.ok(head instanceof Approver);
});
