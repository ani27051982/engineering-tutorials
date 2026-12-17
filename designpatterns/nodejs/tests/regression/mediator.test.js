// Regression: fixtures/regression/mediator.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import { ChatRoom, User, MembershipError } from '../../behavioral/mediator/chat-room.js';

for (const c of loadFixture('mediator').cases) {
  test(`mediator: ${c.name}`, () => {
    const room = new ChatRoom();
    /** One User per distinct name, created when the name first appears. */
    const users = new Map();
    const user = (name) => {
      if (!users.has(name)) users.set(name, new User(name, room));
      return users.get(name);
    };
    const results = c.ops.map((op) => {
      const [kind, ...args] = op;
      (kind === 'send_to' ? args.slice(0, 2) : args.slice(0, 1)).forEach(user);
      try {
        switch (kind) {
          case 'join': room.join(user(args[0])); return null;
          case 'leave': room.leave(user(args[0])); return null;
          case 'send': return user(args[0]).send(args[1]);
          case 'send_to': user(args[0]).sendTo(args[1], args[2]); return null;
          default: throw new Error(`unknown op ${kind}`);
        }
      } catch (err) {
        if (err instanceof MembershipError || err instanceof RangeError) return ERROR;
        throw err;
      }
    });
    const logs = Object.fromEntries([...users].map(([name, u]) => [name, u.received()]));
    assert.deepEqual({ results, logs }, c.expected);
  });
}
