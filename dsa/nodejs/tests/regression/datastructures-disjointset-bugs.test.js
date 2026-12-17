// Named regression tests for union-find (contract section 10).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { DisjointSet } from '../../datastructures/disjointset/disjoint-set.js';

describe('DS disjoint set: known bugs', () => {
  it('union_by_rank_tie_makes_first_root_parent', () => {
    // Broken version: on a tie the SECOND root becomes the parent, so find() returns other roots.
    const sets = new DisjointSet(4);
    sets.union(1, 0);
    assert.equal(sets.find(0), 1);
    sets.union(3, 2);
    sets.union(3, 1); // both rank 1: 3 wins
    for (let x = 0; x < 4; x += 1) assert.equal(sets.find(x), 3);
  });

  it('union_by_rank_increments_rank_only_on_tie', () => {
    // Broken version: rank grows on every union, so a small tree can swallow a big one's root.
    const sets = new DisjointSet(5);
    sets.union(0, 1); // tie: root 0, rank 1
    sets.union(0, 2); // 0 has rank 1 > 0: root 0 keeps rank 1
    sets.union(3, 4); // tie: root 3, rank 1
    sets.union(3, 0); // tie again (1 vs 1): root 3 wins
    assert.equal(sets.find(2), 3);
    // Had rank(0) wrongly become 2 after the second union, root 0 would have won.
  });

  it('union_same_set_returns_false_and_keeps_count', () => {
    // Broken version: decrements the set count even when both are already together.
    const sets = new DisjointSet(3);
    assert.equal(sets.union(0, 1), true);
    assert.equal(sets.count(), 2);
    assert.equal(sets.union(1, 0), false);
    assert.equal(sets.union(0, 0), false);
    assert.equal(sets.count(), 2);
    assert.equal(sets.sizeOf(1), 2);
  });
});
