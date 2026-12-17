# Power of two

## What it is
Is `n` one of 1, 2, 4, 8, ...? In binary a power of two has exactly one 1 bit.

```python
is_power_of_two(n: int) -> bool
```

Inputs are 32-bit signed integers; negatives and 0 give `False`. No errors.

## How it works
`n - 1` flips the single set bit and turns every bit below it on, so the two share no bits:

```
n     = 0100 0000
n - 1 = 0011 1111
n & (n - 1) = 0
```

Any other positive number keeps its highest bit in `n & (n - 1)`. So the test is
`n > 0 and n & (n - 1) == 0`. The `n > 0` part comes first: 0 would pass the bit test,
and negative numbers are never powers of two (and `-2^31` is not representable in R).

## Complexity
O(1) time and space.

## When to use it
* Validating sizes for power-of-two buffers, hash tables and FFTs.
* Fast modulo by a power of two: `x & (n - 1)` equals `x % n`.
* Round up to the next power of two with `1 << (n - 1).bit_length()`.

## Usage
```python
from algorithms.bitmanipulation.poweroftwo import is_power_of_two

assert is_power_of_two(64)
assert not is_power_of_two(0)
assert not is_power_of_two(-8)
```

## Common mistakes
* Forgetting `n > 0`: 0 is reported as a power of two.
* Precedence in C, Java, JavaScript and Go-like languages: `n & (n - 1) == 0` parses as
  `n & ((n - 1) == 0)`. Python binds `&` tighter than `==`, but the parentheses make the
  intent clear anyway.
* Counting bits with a loop or using floating-point `log2` (rounding errors for large n).

## How to run
Run the demo in `main()` at the end of `power_of_two.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.bitmanipulation.poweroftwo.power_of_two
```

## Related lessons
[Count set bits](../countsetbits/README.md), [fast power](../../math/fastpower/README.md).
