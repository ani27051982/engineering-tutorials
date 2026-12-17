# Disjoint set (union-find) (Rust)

`DisjointSet` in [`mod.rs`](mod.rs): the elements `0..n` partitioned into groups, with near-constant
time "merge two groups" and "are these two in the same group?".

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `disjointset`.

```bash
cd dsa/rust
cargo run --example disjointset    # or: make run EXAMPLE=disjointset
```

## What it is

Each group is a tree of `parent` links; its root is the group's **representative**. Two elements are
in the same group exactly when they have the same root. Nothing else is stored, which is why it is
so fast and so small.

## How it works

1. **new(n)**: every element is its own root (`parent[i] = i`), rank 0, size 1. `count() == n`.
2. **find(x)**: follow `parent` up to the root. Then **path compression**: point every node on that
   path straight at the root, so the next `find` is one step. Compression never changes which node
   is the root.
3. **union(a, b)**: find both roots. Same root: return `false`, nothing changes. Otherwise **union
   by rank**: the root with the smaller rank goes under the other. On a tie the **first** argument's
   root becomes the parent and its rank goes up by one (the exact rule every language here shares,
   because the fixtures compare roots). Sizes add up and `count` drops by one.
4. **connected(a, b)** is `find(a) == find(b)`; **size_of(x)** reads the size stored at the root.
5. **groups()**: every group as a sorted list, groups ordered by their smallest element. One pass
   over `0..n` in order produces exactly that, no sorting needed.

Rank is an upper bound on a root's tree height. It only grows when two equal-rank trees merge, so a
tree of rank r has at least 2^r elements and heights stay O(log n) even without compression.

## Complexity

α is the inverse Ackermann function: at most 4 for any n that fits in memory.

| Operation | Time |
|---|---|
| `find`, `union`, `connected`, `size_of` | O(α(n)) amortised |
| `count`, `len` | O(1) |
| `groups` | O(n α(n)) |
| space | O(n) |

`find` takes `&mut self` because path compression rewrites links even though the partition does not
change.

## When to use it

Whenever groups only ever merge: Kruskal's minimum spanning tree, connected components while edges
arrive, detecting a cycle in an undirected graph (an edge whose ends are already connected),
percolation, image segmentation, unifying type variables. It cannot **split** a group or delete an
edge; for that, recompute with BFS/DFS or use a dynamic-connectivity structure.

## API

| Fixture name | Rust | Returns |
|---|---|---|
| `new(n)` | `DisjointSet::new(n)` | |
| `find(x)` | `find(x)` | `Result<usize, DsaError>` (`IndexOutOfBounds`) |
| `union(a, b)` | same | `Result<bool, DsaError>`: whether two groups merged |
| `connected(a, b)` | same | `Result<bool, DsaError>` |
| `count()` | same | number of groups |
| `size_of(x)` | same | `Result<usize, DsaError>` |
| `groups()` | same | `Vec<Vec<usize>>` |
| `size()` / `is_empty()` | `len()` / same | number of elements |

## Usage

```rust
use dsa::datastructures::disjointset::DisjointSet;

let mut sets = DisjointSet::new(5);
assert_eq!(sets.union(0, 1), Ok(true));
assert_eq!(sets.union(3, 4), Ok(true));
assert_eq!(sets.union(1, 0), Ok(false)); // already together
assert_eq!(sets.find(1), Ok(0)); // tie: the first argument's root won
assert_eq!(sets.count(), 3);
assert_eq!(sets.groups(), vec![vec![0, 1], vec![2], vec![3, 4]]);
```

## Common mistakes

* Letting the second root win a tie, or picking arbitrarily (`union_by_rank_tie_makes_first_root_parent`).
* Incrementing rank on every union instead of only on ties (`union_by_rank_increments_rank_only_on_tie`).
* Decrementing `count` (or adding sizes) when both elements were already in the same group
  (`union_same_set_returns_false_and_keeps_count`).
* Comparing ranks (or sizes) of the elements instead of their roots.
* Linking `parent[a] = b` without finding roots first, which breaks the trees.

## Related lessons

[Kruskal](../../algorithms/minimumspanningtree/kruskal/README.md),
[connected components](../../algorithms/graphtraversal/connectedcomponents/README.md),
[cycle detection](../../algorithms/graphtraversal/cycledetection/README.md),
[graph](../graph/README.md).
