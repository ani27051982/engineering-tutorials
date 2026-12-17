// Regression: named tests for chain of responsibility, iterator, mediator and
// memento bugs that are easy to reintroduce. Each test name says which bug.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { defaultChain, REJECTED } from '../../behavioral/chainofresponsibility/approval-chain.js';
import {
  Playlist, ReverseIterator, PagedSongApi, PaginatedIterator,
} from '../../behavioral/iterator/playlist.js';
import { ChatRoom, User } from '../../behavioral/mediator/chat-room.js';
import { Editor, History } from '../../behavioral/memento/editor-memento.js';

test('bug: amount < limit escalated a claim of exactly the limit', () => {
  assert.equal(defaultChain().approve(100_000).approvedBy, 'TeamLead');
  assert.equal(defaultChain().approve(500_000).approvedBy, 'Manager');
});

test('bug: the end of the chain returned an empty path when rejecting', () => {
  assert.deepEqual(defaultChain().approve(1e9), { approvedBy: REJECTED, path: ['TeamLead', 'Manager', 'Director'] });
});

test('bug: filter hasNext consumed a match, so every other song was lost', () => {
  const p = new Playlist();
  for (const t of ['A', 'B', 'C']) p.add(t, 'rock');
  const it = p.genreIterator('rock');
  const seen = [];
  while (it.hasNext() && it.hasNext()) seen.push(it.next().title);
  assert.deepEqual(seen, ['A', 'B', 'C']);
});

test('bug: reverse iterator stopped at pos > 0 and skipped the first element', () => {
  assert.deepEqual([...new ReverseIterator(['first', 'second'])], ['second', 'first']);
});

test('bug: paginated iterator fetched eagerly or asked for a page past the end', () => {
  const api = new PagedSongApi([1, 2, 3, 4].map((i) => ({ title: `${i}`, genre: 'pop' })), 2);
  const it = new PaginatedIterator(api);
  assert.equal(api.fetchCount(), 0);
  assert.equal([...it].length, 4);
  assert.equal(it.hasNext(), false);
  assert.equal(api.fetchCount(), 2);
});

test('bug: broadcast echoed the message back to its sender', () => {
  const room = new ChatRoom();
  const alice = new User('alice', room);
  room.join(alice);
  room.join(new User('bob', room));
  assert.equal(alice.send('hi'), 1);
  assert.deepEqual(alice.received(), []);
});

test('bug: a full history dropped the newest snapshot instead of the oldest', () => {
  const editor = new Editor();
  const history = new History(2);
  for (const w of ['one ', 'two ', 'three']) {
    editor.type(w);
    history.push(editor.save());
  }
  editor.type('!');
  editor.restore(history.pop());
  assert.equal(editor.text(), 'one two three');
});

test('bug: a snapshot that shared state with the editor saw later edits', () => {
  const editor = new Editor();
  editor.type('draft');
  const snap = editor.save();
  editor.backspace(5);
  editor.type('rewritten');
  editor.restore(snap);
  assert.deepEqual([editor.text(), editor.cursor()], ['draft', 5]);
});
