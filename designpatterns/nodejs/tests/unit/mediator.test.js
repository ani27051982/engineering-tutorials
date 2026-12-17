// Unit tests: behavioral/mediator
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ChatRoom, User, MembershipError } from '../../behavioral/mediator/chat-room.js';

function roomWith(...names) {
  const room = new ChatRoom();
  const users = Object.fromEntries(names.map((n) => [n, new User(n, room)]));
  for (const u of Object.values(users)) room.join(u);
  return { room, u: users };
}

test('broadcast reaches everyone but the sender', () => {
  const { u } = roomWith('alice', 'bob', 'carol');
  assert.equal(u.alice.send('hi'), 2);
  assert.deepEqual(u.alice.received(), []);
  assert.deepEqual(u.bob.received(), ['alice: hi']);
  assert.deepEqual(u.carol.received(), ['alice: hi']);
});

test('a direct message reaches only the recipient', () => {
  const { u } = roomWith('alice', 'bob', 'carol');
  assert.equal(u.alice.sendTo('bob', 'psst'), undefined);
  assert.deepEqual(u.bob.received(), ['alice (direct): psst']);
  assert.deepEqual(u.carol.received(), []);
});

test('joining twice and leaving twice are errors', () => {
  const { room, u } = roomWith('alice');
  assert.throws(() => room.join(u.alice), MembershipError);
  assert.throws(() => room.join(new User('alice', room)), MembershipError);
  room.leave(u.alice);
  assert.throws(() => room.leave(u.alice), MembershipError);
});

test('an outsider cannot send, and nobody can message an outsider', () => {
  const { room, u } = roomWith('alice');
  const mallory = new User('mallory', room);
  assert.throws(() => mallory.send('spam'), MembershipError);
  assert.throws(() => mallory.sendTo('alice', 'spam'), MembershipError);
  assert.throws(() => u.alice.sendTo('mallory', 'hello?'), MembershipError);
  assert.deepEqual(u.alice.received(), []);
});

test("an impostor with a member's name cannot speak for them", () => {
  const { room, u } = roomWith('alice', 'bob');
  const impostor = new User('alice', room);
  assert.throws(() => impostor.send('I am alice'), MembershipError);
  assert.throws(() => room.leave(impostor), MembershipError);
  assert.deepEqual(u.bob.received(), []);
});

test('a direct message to yourself is rejected', () => {
  const { u } = roomWith('alice');
  assert.throws(() => u.alice.sendTo('alice', 'note'), RangeError);
});

test('a user who left keeps history and rejoins at the end', () => {
  const { room, u } = roomWith('alice', 'bob', 'carol');
  u.bob.send('one');
  room.leave(u.alice);
  u.bob.send('two');
  room.join(u.alice);
  assert.deepEqual(room.members(), ['bob', 'carol', 'alice']);
  u.bob.send('three');
  assert.deepEqual(u.alice.received(), ['bob: one', 'bob: three']);
});

test('received() returns a copy', () => {
  const { u } = roomWith('alice', 'bob');
  u.alice.send('x');
  u.bob.received().length = 0;
  assert.deepEqual(u.bob.received(), ['alice: x']);
});

test('a member leaving during delivery does not break the broadcast', () => {
  const room = new ChatRoom();
  class Quitter extends User {
    receive(message) {
      super.receive(message);
      room.leave(this);
    }
  }
  const alice = new User('alice', room);
  const carol = new User('carol', room);
  room.join(alice);
  room.join(new Quitter('q', room));
  room.join(carol);
  assert.equal(alice.send('bye'), 2);
  assert.deepEqual(carol.received(), ['alice: bye']);
  assert.deepEqual(room.members(), ['alice', 'carol']);
});
