# Single number (Rust)

`single_number` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `bitmanipulation_singlenumber`.

```bash
cd dsa/rust
cargo run --example bitmanipulation_singlenumber    # or: make run EXAMPLE=bitmanipulation_singlenumber
```

## What it is

Every value in the list appears exactly twice, except one: find it in one pass with O(1) extra
memory. `[4, 1, 2, 1, 2]` → 4.

## How it works

XOR all the values. XOR is commutative and associative, `x ^ x = 0` and `x ^ 0 = x`, so the pairs
cancel whatever their order and only the single value remains. The accumulator starts at 0, the
identity of XOR. Negative numbers work too: XOR acts on their two's-complement bits.

The precondition (pairs plus one single) is not validated; on other input the result is just the
XOR of everything. An empty list is an error (`DsaError::Empty`).

## Complexity

| | |
|---|---|
| Time | O(n) |
| Extra space | O(1) (a hash set would need O(n)) |

## When to use it

Finding the odd one out (a missing number: XOR `0..=n` with the list), parity checks, RAID-5
parity (any lost block is the XOR of the others), swapping without a temporary.

## Usage

```rust
use dsa::algorithms::bitmanipulation::singlenumber::single_number;

assert_eq!(single_number(&[4, 1, 2, 1, 2])?, 4);
assert_eq!(single_number(&[-3, 5, 5])?, -3);
assert!(single_number(&[]).is_err());
```

## Common mistakes

* Starting the accumulator at `nums[0]` and then XOR-ing every element, which cancels `nums[0]`.
* Using it when values appear three times (that needs per-bit counting modulo 3).
* Returning 0 for an empty list, which is indistinguishable from a real answer of 0.

## Related lessons

[countsetbits](../countsetbits/README.md), [hashtable](../../../datastructures/hashtable/README.md).
