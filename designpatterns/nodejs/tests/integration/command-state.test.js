// Integration 4: command objects drive the order state machine, with undo/redo.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CommandHistory } from '../../behavioral/command/text-editor.js';
import { Order, InvalidTransitionError } from '../../behavioral/state/order-state.js';

/** A command that applies one lifecycle event and can undo it via a state memento. */
class TransitionCommand {
  /**
   * @param {Order} order
   * @param {string} event
   */
  constructor(order, event) {
    this.order = order;
    this.event = event;
    this.before = null;
  }

  execute() {
    const token = this.order.snapshot();
    this.order.apply(this.event); // throws on an invalid event, so `before` stays unset
    this.before = token;
  }

  undo() {
    this.order.restore(this.before);
  }
}

test('commands move the order and undo walks it back', () => {
  const order = new Order('o1');
  const history = new CommandHistory();
  history.execute(new TransitionCommand(order, 'pay'));
  history.execute(new TransitionCommand(order, 'ship'));
  assert.equal(order.state, 'SHIPPED');
  history.undo();
  assert.equal(order.state, 'PAID');
  history.undo();
  assert.equal(order.state, 'NEW');
  history.redo();
  assert.equal(order.state, 'PAID');
});

test('an invalid transition is rejected and not added to the history', () => {
  const order = new Order('o1');
  const history = new CommandHistory();
  assert.throws(() => history.execute(new TransitionCommand(order, 'ship')), InvalidTransitionError);
  assert.equal(order.state, 'NEW');
  assert.equal(history.canUndo, false);
});

test('undo of a cancel lets the order continue on the normal path', () => {
  const order = new Order('o1');
  const history = new CommandHistory();
  history.execute(new TransitionCommand(order, 'pay'));
  history.execute(new TransitionCommand(order, 'cancel'));
  assert.throws(() => history.execute(new TransitionCommand(order, 'ship')), InvalidTransitionError);
  history.undo();
  history.execute(new TransitionCommand(order, 'ship'));
  history.execute(new TransitionCommand(order, 'deliver'));
  assert.equal(order.state, 'DELIVERED');
  assert.equal(history.canRedo, false, 'new commands cleared the undone cancel');
});
