// Named regression tests for the doubly and circular linked lists (contract section 1-2).
// Each test name is the bug's name; the comment says what the broken version did.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { DoublyLinkedList } from '../../datastructures/linkedlist/doubly-linked-list.js';
import { CircularLinkedList } from '../../datastructures/linkedlist/circular-linked-list.js';
import { EmptyCollectionError } from '../../datastructures/errors.js';

describe('DS linked list variants: known bugs', () => {
  it('doubly_pop_last_node_clears_both_head_and_tail', () => {
    // Broken version: popFront of the only node clears head but leaves tail, so the
    // backward walk still shows the removed value and pushBack links to a ghost node.
    const list = DoublyLinkedList.from([7]);
    assert.equal(list.popFront(), 7);
    assert.deepEqual(list.toListReverse(), []);
    assert.throws(() => list.peekBack(), EmptyCollectionError);
    list.pushBack(8);
    assert.deepEqual(list.toList(), [8]);
    assert.deepEqual(list.toListReverse(), [8]);
    assert.equal(list.popBack(), 8);
    assert.deepEqual(list.toList(), []);
  });

  it('doubly_insert_middle_fixes_both_back_links', () => {
    // Broken version: insert forgets `after.prev = node`, so walking prev links skips it.
    const list = DoublyLinkedList.from([1, 2, 4, 5]);
    list.insert(2, 3);
    assert.deepEqual(list.toList(), [1, 2, 3, 4, 5]);
    assert.deepEqual(list.toListReverse(), [5, 4, 3, 2, 1]);
    list.insert(4, 9); // closer to the tail: the walk starts from the back
    assert.deepEqual(list.toListReverse(), [5, 9, 4, 3, 2, 1]);
  });

  it('doubly_reverse_swaps_head_and_tail', () => {
    // Broken version: swaps prev/next of every node but keeps head/tail, losing the list.
    const list = DoublyLinkedList.from([1, 2, 3]);
    list.reverse();
    assert.deepEqual(list.toList(), [3, 2, 1]);
    assert.deepEqual(list.toListReverse(), [1, 2, 3]);
    assert.equal(list.peekFront(), 3);
    assert.equal(list.peekBack(), 1);
    list.pushBack(0);
    assert.deepEqual(list.toList(), [3, 2, 1, 0]);
  });

  it('circular_remove_tail_moves_tail_back', () => {
    // Broken version: removing the tail node leaves `tail` pointing at the detached node.
    const list = CircularLinkedList.from([1, 2, 3]);
    assert.equal(list.remove(3), true);
    assert.equal(list.peekBack(), 2);
    list.pushBack(4);
    assert.deepEqual(list.toList(), [1, 2, 4]);
    assert.deepEqual(list.cycle(5), [1, 2, 4, 1, 2]);
  });

  it('circular_single_node_points_to_itself', () => {
    // Broken version: a single node's next is null, so cycle(3) stops (or crashes) after one value,
    // and popping it leaves a dangling tail.
    const list = CircularLinkedList.from([5]);
    assert.deepEqual(list.cycle(3), [5, 5, 5]);
    assert.equal(list.popFront(), 5);
    assert.equal(list.size(), 0);
    assert.throws(() => list.peekFront(), EmptyCollectionError);
    assert.deepEqual(list.cycle(3), []);
  });

  it('circular_rotate_uses_k_mod_size', () => {
    // Broken version: walks all k steps (slow for huge k) or mishandles k >= size.
    const list = CircularLinkedList.from([1, 2, 3, 4, 5]);
    list.rotate(13);
    assert.deepEqual(list.toList(), [4, 5, 1, 2, 3]);
    list.rotate(1e15); // 1e15 mod 5 = 0: finishes instantly
    assert.deepEqual(list.toList(), [4, 5, 1, 2, 3]);
  });
});
