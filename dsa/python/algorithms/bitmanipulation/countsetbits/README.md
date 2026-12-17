# Count set bits (population count)

## What it is
The number of 1 bits in a non-negative integer: `13 = 0b1101` has 3.

```python
count_set_bits(n: int) -> int     # 0 <= n < 2^31
```

Raises `ValueError` if `n < 0` or `n >= 2^31` (the same 32-bit range in every language).

## How it works
Kernighan's trick: `n & (n - 1)` clears the **lowest** set bit, because subtracting 1
flips that bit to 0 and every 0 below it to 1.

```
n       = 1101 1000
n - 1   = 1101 0111
n & n-1 = 1101 0000   (one bit fewer)
```

Repeat until `n == 0`, counting the steps.

## Complexity
O(number of set bits) ≤ 31 iterations, O(1) space. Shifting one bit at a time always
costs O(bit width).

## When to use it
* Hamming distance (`count_set_bits(a ^ b)`), counting elements in a bitmask subset,
  chess bitboards, Bloom filter fill.
* In production Python use `int.bit_count()` (3.10+) or `bin(n).count("1")`; CPUs have a
  `popcnt` instruction.

## Usage
```python
from algorithms.bitmanipulation.countsetbits import count_set_bits

assert count_set_bits(13) == 3
assert count_set_bits(0) == 0
assert count_set_bits(2**31 - 1) == 31
```

## Common mistakes
* Negative input: in Python `n &= n - 1` on a negative `n` never reaches 0 (two's
  complement has infinitely many leading 1 bits), and a shift loop with an arithmetic
  right shift spins forever in fixed-width languages. Check the range first.
* Writing `n & n - 1` in C-like languages is fine, but `n & n - 1 == 0` is not (precedence).

## How to run
Run the demo in `main()` at the end of `count_set_bits.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.bitmanipulation.countsetbits.count_set_bits
```

## Related lessons
[Power of two](../poweroftwo/README.md) (same trick), [bitmask subsets](../bitmasksubsets/README.md).
