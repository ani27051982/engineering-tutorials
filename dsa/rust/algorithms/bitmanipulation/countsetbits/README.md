# Count set bits (Rust)

`count_set_bits` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `bitmanipulation_countsetbits`.

```bash
cd dsa/rust
cargo run --example bitmanipulation_countsetbits    # or: make run EXAMPLE=bitmanipulation_countsetbits
```

## What it is

The number of 1 bits in an integer, also called the population count or Hamming weight:
`0b1011_0100` has 4. Inputs must be in `0..2^31`, the range all six languages of the course
represent the same way.

## How it works

Brian Kernighan's trick: `n & (n − 1)` is `n` with its lowest set bit cleared, because subtracting
1 flips that bit to 0 and every 0 below it to 1.

```text
n         = 1011 0100
n − 1     = 1011 0011
n & (n−1) = 1011 0000
```

Repeat until `n` is 0 and count the steps. The range is checked first: a negative number with an
arithmetic right-shift loop (`n >>= 1`) never reaches 0.

## Complexity

| | |
|---|---|
| Time | O(number of set bits), at most 31 iterations |
| Extra space | O(1) |

## When to use it

Hamming distance (`count_set_bits(a ^ b)`), counting members of a bitmask set, parity, chess
bitboards. In production Rust call `u32::count_ones`, which compiles to a single `popcnt`
instruction where available.

## Usage

```rust
use dsa::algorithms::bitmanipulation::countsetbits::count_set_bits;

assert_eq!(count_set_bits(255)?, 8);
assert_eq!(count_set_bits(0)?, 0);
assert!(count_set_bits(-1).is_err());
```

## Common mistakes

* An infinite loop on negative input with a sign-extending shift.
* Looping over all 32 or 64 bit positions: correct but slower for sparse numbers.
* Forgetting the parentheses in `n & (n - 1)` in languages where `-` and `&` bind differently.

## Related lessons

[poweroftwo](../poweroftwo/README.md), [singlenumber](../singlenumber/README.md),
[bitmasksubsets](../bitmasksubsets/README.md).
