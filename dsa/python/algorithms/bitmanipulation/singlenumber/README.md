# Single number (XOR)

## What it is
Every value in a list appears exactly twice except one. Find it in O(n) time and O(1)
extra space.

```python
single_number(nums: Sequence[int]) -> int
```

Raises `ValueError` for an empty list. The "exactly twice" precondition is not checked.

## How it works
XOR the whole list. XOR is associative and commutative, `x ^ x = 0` and `x ^ 0 = x`, so
the pairs cancel in any order and only the lonely value remains:

```
4 ^ 1 ^ 2 ^ 1 ^ 2  =  4 ^ (1 ^ 1) ^ (2 ^ 2)  =  4 ^ 0 ^ 0  =  4
```

Start the accumulator at 0, the identity.

## Complexity
O(n) time, O(1) extra space. A set or `Counter` solves it in O(n) space.

## When to use it
* Finding the unpaired item, the missing number in `0..n` (XOR with all indices too),
  swapping without a temporary, parity checks.
* Variants: two lonely values (split by any set bit of their XOR); values appearing three
  times (count bits modulo 3).

## Usage
```python
from algorithms.bitmanipulation.singlenumber import single_number

assert single_number([4, 1, 2, 1, 2]) == 4
assert single_number([-3, 7, 7]) == -3
```

## Common mistakes
* Initialising the accumulator with `nums[0]` and then XOR-ing every element, including
  `nums[0]` again (cancels it).
* Expecting an error when the precondition does not hold: the result is just the XOR.

## How to run
Run the demo in `main()` at the end of `single_number.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.bitmanipulation.singlenumber.single_number
```

## Related lessons
[Count set bits](../countsetbits/README.md), [bitmask subsets](../bitmasksubsets/README.md).
