// Unit tests: behavioral/memento
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Editor, History, Snapshot, EmptyHistoryError } from '../../behavioral/memento/editor-memento.js';

test('type inserts at the cursor', () => {
  const e = new Editor();
  e.type('held');
  e.moveTo(2);
  e.type('LLO WOR');
  assert.equal(e.text(), 'heLLO WORld');
  assert.equal(e.cursor(), 9);
});

test('moveTo bounds', () => {
  const e = new Editor();
  e.type('abc');
  e.moveTo(0);
  e.moveTo(3);
  for (const bad of [-1, 4, 1.5]) assert.throws(() => e.moveTo(bad), RangeError);
  assert.equal(e.cursor(), 3);
});

test('backspace deletes before the cursor and clamps', () => {
  const e = new Editor();
  e.type('abcdef');
  e.moveTo(4);
  e.backspace(2);
  assert.deepEqual([e.text(), e.cursor()], ['abef', 2]);
  e.backspace(10);
  assert.deepEqual([e.text(), e.cursor()], ['ef', 0]);
  assert.throws(() => e.backspace(-1), RangeError);
});

test('save and restore round trip', () => {
  const e = new Editor();
  e.type('Hello');
  e.moveTo(1);
  const snap = e.save();
  e.type('XYZ');
  e.restore(snap);
  assert.deepEqual([e.text(), e.cursor()], ['Hello', 1]);
});

test('a snapshot from another editor (or a forged one) is rejected', () => {
  const a = new Editor();
  const b = new Editor();
  a.type('mine');
  assert.throws(() => b.restore(a.save()), RangeError);
  assert.throws(() => b.restore(new Snapshot()), RangeError);
  assert.equal(b.text(), '');
});

test('a snapshot is opaque and frozen', () => {
  const e = new Editor();
  e.type('secret');
  const snap = e.save();
  assert.deepEqual(Object.keys(snap), []);
  assert.deepEqual(Object.getOwnPropertyNames(snap), []);
  assert.ok(Object.isFrozen(snap));
  assert.ok(!JSON.stringify(snap).includes('secret'));
  assert.ok(!String(snap).includes('secret'));
  assert.throws(() => { 'use strict'; snap.text = 'hacked'; }, TypeError);
  e.type('!');
  e.restore(snap);
  assert.equal(e.text(), 'secret');
});

test('history is LIFO and bounded, dropping the oldest', () => {
  const history = new History(2);
  const e = new Editor();
  const snaps = [];
  for (const w of ['a', 'b', 'c']) {
    e.type(w);
    snaps.push(e.save());
    history.push(snaps.at(-1));
  }
  assert.equal(history.size(), 2);
  assert.equal(history.pop(), snaps[2]);
  assert.equal(history.pop(), snaps[1]);
  assert.equal(history.isEmpty(), true);
});

test('pop on an empty history is an error', () => {
  assert.throws(() => new History(1).pop(), EmptyHistoryError);
});

test('history rejects a size below one', () => {
  assert.throws(() => new History(0), RangeError);
});

test('history stores anything: the caretaker never looks inside', () => {
  const history = new History(3);
  const token = Symbol('opaque');
  history.push(token);
  assert.equal(history.pop(), token);
});
