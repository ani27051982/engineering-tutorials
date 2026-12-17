// Named regression tests for DATA STRUCTURE bugs that are easy to reintroduce.
// The test name says which bug; the comment says what the broken version did.
// A new lesson adds its own named bugs in its own file (datastructures-<topic>-bugs.test.js).
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { Queue } from '../../datastructures/queue/queue.js';
import { LinkedList } from '../../datastructures/linkedlist/linked-list.js';
import { BinarySearchTree } from '../../datastructures/binarysearchtree/binary-search-tree.js';
import { DynamicArray } from '../../datastructures/array/dynamic-array.js';

it('queue keeps FIFO order when it wraps around and then grows', () => {
  // Broken version: growing copies slot i to slot i, so a wrapped queue comes out scrambled.
  const q = new Queue();
  [1, 2, 3].forEach((x) => q.enqueue(x));
  q.dequeue();
  q.dequeue();
  [4, 5, 6, 7, 8, 9, 10].forEach((x) => q.enqueue(x));
  const out = [];
  while (!q.isEmpty()) out.push(q.dequeue());
  assert.deepEqual(out, [3, 4, 5, 6, 7, 8, 9, 10]);
});

it('BST remove of the root with two children keeps the BST property and size', () => {
  // Broken versions: forgetting to delete the successor (duplicate value) or losing its right child.
  const tree = BinarySearchTree.from([50, 30, 70, 60, 80, 65]);
  assert.equal(tree.remove(50), true);
  assert.deepEqual(tree.inorder(), [30, 60, 65, 70, 80]);
  assert.deepEqual(tree.preorder(), [60, 30, 70, 65, 80]);
  assert.equal(tree.size(), 5);
});

it('BST operations do not overflow the stack on a 20,000-node degenerate tree', () => {
  // Broken version: recursive height/inorder walking a sorted-insert "linked list" tree.
  // 20,000 levels is well past Node's default call-stack depth (roughly 10,000-12,000 frames).
  // Building it is O(n^2) because every insert walks the whole path, so keep n modest.
  const tree = new BinarySearchTree();
  for (let i = 0; i < 20_000; i += 1) tree.insert(i);
  assert.equal(tree.height(), 20_000);
  assert.equal(tree.inorder().length, 20_000);
  assert.equal(tree.remove(0), true);
});

it('linked list tail is updated after removing the last node by value', () => {
  // Broken version: remove() splices the node out but tail still points at it,
  // so the next pushBack attaches to a detached node and disappears.
  const list = LinkedList.from([1, 2]);
  list.remove(2);
  list.pushBack(3);
  assert.deepEqual(list.toList(), [1, 3]);
  list.remove(1);
  list.remove(3);
  list.pushBack(4);
  assert.deepEqual(list.toList(), [4]);
});

it('dynamic array insert into a full array grows before shifting', () => {
  // Broken version: shifting first writes past capacity and loses the last element.
  const a = DynamicArray.from([1, 2, 3, 4]);
  a.insert(0, 0);
  assert.deepEqual(a.toList(), [0, 1, 2, 3, 4]);
  assert.equal(a.capacity(), 8);
});
