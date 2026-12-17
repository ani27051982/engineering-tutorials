# Container with most water (Rust)

`max_area` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `twopointers_containerwithmostwater`.

```bash
cd dsa/rust
cargo run --example twopointers_containerwithmostwater    # or: make run EXAMPLE=twopointers_containerwithmostwater
```

## What it is

`heights[i]` is a vertical wall at position `i`. Two walls and the floor form a container holding
`(j − i) × min(heights[i], heights[j])` water. Find the maximum. All pairs is O(n²); two pointers
do it in O(n).

## How it works

1. Start with the widest container: `i = 0`, `j = len − 1`.
2. Record its area.
3. Move the **shorter** wall inward. The area is limited by the shorter wall; moving the taller
   one can only shrink the width without raising that limit, so no container it skips could be
   better.
4. Stop when the pointers meet. Fewer than two walls hold 0.

## Complexity

| | |
|---|---|
| Time | O(n) |
| Extra space | O(1) |

## When to use it

The puzzle itself, and as the standard example of proving a two-pointer move safe: argue that
every pair you skip cannot beat the best one already seen.

## Usage

```rust
use dsa::algorithms::twopointers::containerwithmostwater::max_area;

assert_eq!(max_area(&[1, 8, 6, 2, 5, 4, 8, 3, 7]), 49); // walls at 1 and 8
assert_eq!(max_area(&[2]), 0);
```

## Common mistakes

* Moving the taller wall, which can skip the optimum.
* Using the taller wall's height in the area.
* Confusing it with "trapping rain water", which sums water over every position.
