// Regression: fixtures/regression/eventsourcing.json (operation scripts).
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { AccountService, EventStore, MoneyDeposited } from '../../microservices/eventsourcing/event-sourcing.js';

function run(ops) {
  const store = new EventStore();
  const accounts = new AccountService(store);
  const table = {
    open: (id, owner) => accounts.openAccount(id, owner),
    deposit: (id, amount) => accounts.deposit(id, amount),
    withdraw: (id, amount) => accounts.withdraw(id, amount),
    close: (id) => accounts.closeAccount(id),
    balance: (id) => accounts.balance(id),
    version: (id) => store.version(id),
    history: (id) => accounts.history(id),
    // Raw append that bypasses the business rules, to show the version check.
    append_deposit: (id, expected, amount) => store.append(id, expected, [new MoneyDeposited(amount)]),
  };
  return ops.map(([op, ...args]) => {
    try {
      return table[op](...args);
    } catch {
      return ERROR;
    }
  });
}

for (const c of loadFixture('eventsourcing').cases) {
  test(`eventsourcing: ${c.name}`, () => {
    assert.deepEqual(run(c.ops), c.expected);
  });
}
