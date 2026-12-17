// Integration: messages composed in the memento Editor and sent through the
// mediator. A typo is undone through History before sending; a draft that the
// room rejects is restored from the snapshot taken just before sending.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ChatRoom, User, MembershipError } from '../../behavioral/mediator/chat-room.js';
import { Editor, History } from '../../behavioral/memento/editor-memento.js';

/** A user's message box: editing with undo, then send-and-clear. */
class ComposeBox {
  constructor(user) {
    this.user = user;
    this.editor = new Editor();
    this.history = new History(10);
  }

  checkpoint() {
    this.history.push(this.editor.save());
  }

  undo() {
    this.editor.restore(this.history.pop());
  }

  sendTo(recipient) {
    const beforeSend = this.editor.save();
    const text = this.editor.text();
    this.editor.moveTo(text.length);
    this.editor.backspace(text.length); // clear the box, as chat apps do
    try {
      this.user.sendTo(recipient, text);
    } catch (err) {
      this.editor.restore(beforeSend); // the draft is not lost
      throw err;
    }
  }
}

function makeRoom() {
  const room = new ChatRoom();
  const alice = new User('alice', room);
  const bob = new User('bob', room);
  room.join(alice);
  room.join(bob);
  return { room, alice, bob };
}

test('undo a typo, then broadcast the corrected draft', () => {
  const { alice, bob } = makeRoom();
  const box = new ComposeBox(alice);
  box.editor.type('Meeting at ');
  box.checkpoint();
  box.editor.type('13:00 sharp');
  box.undo();
  box.editor.type('14:00');
  assert.equal(alice.send(box.editor.text()), 1);
  assert.deepEqual(bob.received(), ['alice: Meeting at 14:00']);
});

test('a rejected direct message restores the draft', () => {
  const { alice, bob } = makeRoom();
  const box = new ComposeBox(alice);
  box.editor.type('see you soon');
  assert.throws(() => box.sendTo('carol'), MembershipError);
  assert.equal(box.editor.text(), 'see you soon');
  assert.equal(box.editor.cursor(), 'see you soon'.length);
  box.sendTo('bob');
  assert.deepEqual(bob.received(), ['alice (direct): see you soon']);
  assert.equal(box.editor.text(), '');
});

test('a recipient leaving mid-conversation keeps the next draft', () => {
  const { room, alice, bob } = makeRoom();
  const box = new ComposeBox(alice);
  box.editor.type('first');
  box.sendTo('bob');
  room.leave(bob);
  box.editor.type('second');
  assert.throws(() => box.sendTo('bob'), MembershipError);
  assert.equal(box.editor.text(), 'second');
  assert.deepEqual(bob.received(), ['alice (direct): first']);
});
