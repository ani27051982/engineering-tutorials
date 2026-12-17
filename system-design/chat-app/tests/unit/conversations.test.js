/**
 * Unit tests for conversations.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { ConversationStore, MAX_BODY_CHARS, MAX_GROUP_MEMBERS, directConversationId } from '../../src/conversations.js';
import { ChatError, counterIds } from '../../src/errors.js';

const status = (code) => (err) => err instanceof ChatError && err.status === code;
const store = () => new ConversationStore({ clock: new ManualClock(Date.UTC(2026, 0, 1)), ids: counterIds('g') });

describe('ConversationStore: direct conversations', () => {
  it('has one id per pair, whoever opens it', () => {
    assert.equal(directConversationId('bob', 'ana'), 'dm:ana:bob');
    const s = store();
    const a = s.openDirect('ana', 'bob');
    const b = s.openDirect('bob', 'ana');
    assert.equal(a.id, b.id);
    assert.deepEqual(a.members, ['ana', 'bob']);
    assert.equal(s.conversationsOf('ana').length, 1);
  });

  it('rejects a chat with yourself and malformed ids', () => {
    const s = store();
    assert.throws(() => s.openDirect('ana', 'ana'), status(400));
    assert.throws(() => s.openDirect('ana', 'bad id'), status(400));
    assert.throws(() => s.openDirect('ana', ''), status(400));
  });

  it('cannot gain or lose members', () => {
    const s = store();
    const { id } = s.openDirect('ana', 'bob');
    assert.throws(() => s.addMember(id, 'ana', 'cara'), status(400));
    assert.throws(() => s.removeMember(id, 'ana', 'ana'), status(400));
  });
});

describe('ConversationStore: groups', () => {
  it('always includes the creator and dedupes members', () => {
    const g = store().createGroup('ana', { name: ' Team ', members: ['bob', 'bob', 'ana'] });
    assert.equal(g.id, 'g1');
    assert.equal(g.name, 'Team');
    assert.deepEqual(g.members, ['ana', 'bob']);
    assert.equal(g.lastSeq, 0);
  });

  it('validates the name, the members and the size limit', () => {
    const s = store();
    assert.throws(() => s.createGroup('ana', { name: '' }), status(400));
    assert.throws(() => s.createGroup('ana', { name: 'x'.repeat(101) }), status(400));
    assert.throws(() => s.createGroup('ana', { name: 'x', members: 'bob' }), status(400));
    assert.throws(() => s.createGroup('ana', { name: 'x', members: ['ok', 'not ok'] }), status(400));
    const many = Array.from({ length: MAX_GROUP_MEMBERS }, (_, i) => `u${i}`);
    assert.throws(() => s.createGroup('ana', { name: 'big', members: many }), status(400));
    assert.equal(s.createGroup('ana', { name: 'full', members: many.slice(1) }).members.length, MAX_GROUP_MEMBERS);
  });

  it('lets members invite, anyone leave, and only the creator remove others', () => {
    const s = store();
    const { id } = s.createGroup('ana', { name: 'T', members: ['bob'] });
    assert.deepEqual(s.addMember(id, 'bob', 'cara').members, ['ana', 'bob', 'cara']);
    assert.throws(() => s.addMember(id, 'dan', 'eve'), status(404));
    assert.throws(() => s.removeMember(id, 'bob', 'cara'), status(403));
    assert.deepEqual(s.removeMember(id, 'cara', 'cara').members, ['ana', 'bob']);
    assert.deepEqual(s.removeMember(id, 'ana', 'bob').members, ['ana']);
    assert.throws(() => s.removeMember(id, 'ana', 'zed'), status(404));
  });
});

describe('ConversationStore: messages', () => {
  it('numbers messages 1, 2, 3 per conversation', () => {
    const s = store();
    const dm = s.openDirect('ana', 'bob');
    const g = s.createGroup('ana', { name: 'T', members: ['bob'] });
    assert.equal(s.append(dm.id, 'ana', { body: 'a', clientMsgId: '1' }).message.seq, 1);
    assert.equal(s.append(g.id, 'bob', { body: 'b', clientMsgId: '1' }).message.seq, 1);
    assert.equal(s.append(dm.id, 'bob', { body: 'c', clientMsgId: '1' }).message.seq, 2);
    assert.equal(s.get(dm.id).lastSeq, 2);
    assert.equal(s.message(dm.id, 2).body, 'c');
    assert.equal(s.message(dm.id, 3), null);
  });

  it('returns the stored message for a retried clientMsgId', () => {
    const s = store();
    const { id } = s.openDirect('ana', 'bob');
    const first = s.append(id, 'ana', { body: 'hello', clientMsgId: 'x' });
    const retry = s.append(id, 'ana', { body: 'hello', clientMsgId: 'x' });
    assert.equal(retry.duplicate, true);
    assert.deepEqual(retry.message, first.message);
    assert.equal(s.get(id).lastSeq, 1);
  });

  it('rejects non-members (404) and bad input (400)', () => {
    const s = store();
    const { id } = s.openDirect('ana', 'bob');
    assert.throws(() => s.append(id, 'eve', { body: 'x', clientMsgId: '1' }), status(404));
    assert.throws(() => s.append('nope', 'ana', { body: 'x', clientMsgId: '1' }), status(404));
    assert.throws(() => s.append(id, 'ana', { body: '', clientMsgId: '1' }), status(400));
    assert.throws(() => s.append(id, 'ana', { body: 'x'.repeat(MAX_BODY_CHARS + 1), clientMsgId: '1' }), status(400));
    assert.throws(() => s.append(id, 'ana', { body: 'x' }), status(400));
    assert.throws(() => s.append(id, 'ana', { body: 'x', clientMsgId: 'has space' }), status(400));
  });

  it('pages through history by seq', () => {
    const s = store();
    const { id } = s.openDirect('ana', 'bob');
    for (let i = 1; i <= 5; i++) s.append(id, 'ana', { body: `m${i}`, clientMsgId: `${i}` });
    const p1 = s.messages(id, 'bob', { after: 0, limit: 2 });
    assert.deepEqual(p1.messages.map((m) => m.seq), [1, 2]);
    assert.equal(p1.hasMore, true);
    const p3 = s.messages(id, 'bob', { after: 4, limit: 2 });
    assert.deepEqual(p3.messages.map((m) => m.seq), [5]);
    assert.equal(p3.hasMore, false);
    assert.deepEqual(s.messages(id, 'bob', { after: 9 }).messages, []);
    assert.throws(() => s.messages(id, 'bob', { after: -1 }), status(400));
    assert.throws(() => s.messages(id, 'bob', { limit: 0 }), status(400));
    assert.throws(() => s.messages(id, 'eve'), status(404));
  });

  it('timestamps messages with the injected clock', () => {
    const clock = new ManualClock(Date.UTC(2026, 4, 1, 12));
    const s = new ConversationStore({ clock });
    const { id } = s.openDirect('ana', 'bob');
    clock.advance(1500);
    assert.equal(s.append(id, 'ana', { body: 'x', clientMsgId: '1' }).message.sentAt, '2026-05-01T12:00:01.500Z');
  });
});
