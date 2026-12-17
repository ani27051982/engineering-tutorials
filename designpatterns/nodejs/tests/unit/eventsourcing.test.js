// Unit tests: microservices/eventsourcing
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  AccountError, AccountOpened, AccountService, BankAccount, ConcurrencyConflictError, EventStore, MoneyDeposited,
} from '../../microservices/eventsourcing/event-sourcing.js';

function setup() {
  const store = new EventStore();
  return { store, accounts: new AccountService(store) };
}

test('the store versions streams and numbers positions globally', () => {
  const store = new EventStore();
  assert.equal(store.version('a'), 0);
  assert.equal(store.append('a', 0, [new AccountOpened('ann'), new MoneyDeposited(5)]), 2);
  assert.equal(store.append('b', 0, [new AccountOpened('bob')]), 1);
  assert.deepEqual(store.readStream('a').map((r) => [r.version, r.position, r.type]),
    [[1, 1, 'AccountOpened'], [2, 2, 'MoneyDeposited']]);
  assert.deepEqual(store.readAll(2).map((r) => [r.streamId, r.position]), [['b', 3]]);
  assert.deepEqual(store.readStream('nope'), []);
  assert.throws(() => store.append('a', 2, []), RangeError);
});

test('an append with the wrong expected version conflicts', () => {
  const store = new EventStore();
  store.append('a', 0, [new AccountOpened('ann')]);
  assert.throws(() => store.append('a', 0, [new MoneyDeposited(1)]),
    (e) => e instanceof ConcurrencyConflictError && e.streamId === 'a' && e.expected === 0 && e.actual === 1);
  assert.equal(store.version('a'), 1);
});

test('state is rebuilt by replay', () => {
  const { accounts } = setup();
  accounts.openAccount('a1', 'ann');
  accounts.deposit('a1', 5000);
  accounts.withdraw('a1', 1200);
  assert.deepEqual(accounts.load('a1'), new BankAccount('a1', 'ann', 3800, true, 3));
  assert.equal(accounts.balance('a1'), 3800);
  assert.deepEqual(accounts.history('a1'), ['AccountOpened', 'MoneyDeposited', 'MoneyWithdrawn']);
});

test('commands return the new version', () => {
  const { accounts } = setup();
  assert.equal(accounts.openAccount('a1', 'ann'), 1);
  assert.equal(accounts.deposit('a1', 10), 2);
  assert.equal(accounts.withdraw('a1', 10), 3);
  assert.equal(accounts.closeAccount('a1'), 4);
});

test('no overdraft, but withdrawing the whole balance is fine', () => {
  const { accounts } = setup();
  accounts.openAccount('a1', 'ann');
  accounts.deposit('a1', 1000);
  assert.throws(() => accounts.withdraw('a1', 1001), AccountError);
  accounts.withdraw('a1', 1000);
  assert.equal(accounts.balance('a1'), 0);
});

test('amounts must be positive', () => {
  const { accounts } = setup();
  accounts.openAccount('a1', 'ann');
  for (const amount of [0, -5]) {
    assert.throws(() => accounts.deposit('a1', amount), AccountError);
    assert.throws(() => accounts.withdraw('a1', amount), AccountError);
  }
  assert.equal(accounts.load('a1').version, 1);
});

test('an unknown account rejects commands and has an empty history', () => {
  const { accounts } = setup();
  assert.throws(() => accounts.deposit('ghost', 1), AccountError);
  assert.throws(() => accounts.balance('ghost'), AccountError);
  assert.throws(() => accounts.closeAccount('ghost'), AccountError);
  assert.deepEqual(accounts.history('ghost'), []);
});

test('a closed account rejects everything, including reopening', () => {
  const { accounts } = setup();
  accounts.openAccount('a1', 'ann');
  accounts.closeAccount('a1');
  assert.throws(() => accounts.deposit('a1', 1), AccountError);
  assert.throws(() => accounts.withdraw('a1', 1), AccountError);
  assert.throws(() => accounts.closeAccount('a1'), AccountError);
  assert.throws(() => accounts.openAccount('a1', 'bob'), AccountError);
  assert.equal(accounts.balance('a1'), 0);
});

test('closing needs a zero balance', () => {
  const { accounts } = setup();
  accounts.openAccount('a1', 'ann');
  accounts.deposit('a1', 1);
  assert.throws(() => accounts.closeAccount('a1'), AccountError);
});

test('decisions return events and change nothing', () => {
  const { accounts, store } = setup();
  accounts.openAccount('a1', 'ann');
  const account = accounts.load('a1');
  assert.deepEqual(account.deposit(5), [new MoneyDeposited(5)]);
  assert.equal(account.balanceCents, 0);
  assert.equal(store.version('a1'), 1);
});
