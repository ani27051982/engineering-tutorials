# Power of two (Rust)

`is_power_of_two` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `bitmanipulation_poweroftwo`.

```bash
cd dsa/rust
cargo run --example bitmanipulation_poweroftwo    # or: make run EXAMPLE=bitmanipulation_poweroftwo
```

## What it is

Is `n` one of 1, 2, 4, 8, …? A power of two has exactly one set bit, so the test is a single AND.

## How it works

`n > 0 && (n & (n − 1)) == 0`:

1. `n & (n − 1)` clears the lowest set bit; the result is 0 exactly when `n` had at most one set
   bit.
2. `n > 0` rules out 0 (no set bits) and every negative number. It is checked first, so the most
   negative value never reaches `n − 1`, which would overflow.

## Complexity

| | |
|---|---|
| Time | O(1) |
| Extra space | O(1) |

## When to use it

Checking sizes for power-of-two buffers and hash tables (where `i & (size − 1)` replaces
`i % size`), FFT lengths, buddy allocators, alignment checks. Rust's unsigned integers have
`is_power_of_two` and `next_power_of_two` built in.

## Usage

```rust
use dsa::algorithms::bitmanipulation::poweroftwo::is_power_of_two;

assert!(is_power_of_two(1024));
assert!(!is_power_of_two(0));
assert!(!is_power_of_two(-8));
```

## Common mistakes

* `n & (n − 1) == 0` alone, which says 0 is a power of two.
* Operator precedence: in C, Java and JavaScript `n & (n − 1) == 0` parses as
  `n & ((n − 1) == 0)` (Rust and Go give `&` higher precedence, but parenthesise anyway).
* Computing `n − 1` before checking the sign (overflow at the minimum value).

## Related lessons

[countsetbits](../countsetbits/README.md), [strassen](../../divideandconquer/strassen/README.md)
(pads to a power of two).
