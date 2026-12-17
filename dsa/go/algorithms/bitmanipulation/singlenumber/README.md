# Single number (XOR) (Go)

Package `tutorials/dsa/algorithms/bitmanipulation/singlenumber`, file `single_number.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/bitmanipulation/singlenumber/demo
```

## What it is

Every value appears exactly twice except one; find that one in O(n) time
and O(1) extra space.

## How it works

XOR all values, starting from 0. XOR is commutative and associative,
`x ^ x = 0` and `x ^ 0 = x`, so every pair cancels regardless of order and
the lonely value remains:

```
4 ^ 1 ^ 2 ^ 1 ^ 2 = 4 ^ (1 ^ 1) ^ (2 ^ 2) = 4 ^ 0 ^ 0 = 4
```

The precondition is not validated; on other inputs you get the XOR of all
values.

## Complexity

| | Time | Space |
|---|---|---|
| hash set of seen values | O(n) | O(n) |
| `SingleNumber` | O(n) | O(1) |

## When to use it

Finding the odd one out, missing number (`XOR 0..n XOR all values`),
parity checks, swapping without a temporary. Variants (every value three
times) need per-bit counting instead.

## API

```go
func SingleNumber(nums []int) (int, error) // ErrEmpty
```

## Usage

```go
singlenumber.SingleNumber([]int{2, 2, 1}) // 1
```

## Common mistakes

* **Starting the accumulator at `nums[0]`** and then looping over all of
  `nums`: the first value is XOR-ed twice and cancels.
* **Expecting it to detect bad input**: it does not.

## Related lessons

* [Count set bits](../countsetbits/README.md), [Power of two](../poweroftwo/README.md)
