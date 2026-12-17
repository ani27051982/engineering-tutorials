# Subsets as bit masks (Go)

Package `tutorials/dsa/algorithms/bitmanipulation/bitmasksubsets`, file `bitmask_subsets.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/bitmanipulation/bitmasksubsets/demo
```

## What it is

Every subset of `n` items corresponds to an `n`-bit number: bit `i` set
means `items[i]` is in. Counting from `0` to `2^n - 1` therefore lists all
`2^n` subsets, with no recursion.

## How it works

```
mask  bits  subset of [1, 2, 3]
0     000   []
1     001   [1]
2     010   [2]
3     011   [1 2]
4     100   [3]
...
7     111   [1 2 3]
```

1. Reject more than 20 items (2^21 lists would be too many).
2. For `mask = 0 .. 2^n - 1`: collect `items[i]` for each `i` with
   `mask >> i & 1 == 1`, in index order.

## Complexity

| | Time | Space |
|---|---|---|
| `BitmaskSubsets` | O(n * 2^n) | O(n * 2^n) output |

## When to use it

Brute force over all subsets for n up to about 20, bit-mask DP (travelling
salesman over subsets, assignment problems), where the mask also serves as
an array index. Use [backtracking](../../backtracking/subsets/README.md)
when you want to prune branches early.

## API

```go
const MaxItems = 20
func BitmaskSubsets(items []int) ([][]int, error) // ErrTooManyItems
```

## Usage

```go
bitmasksubsets.BitmaskSubsets([]int{1, 2}) // [[] [1] [2] [1 2]]
```

## Common mistakes

* **Reading bit `n-1-i`**: same subsets, elements in reversed order.
* **Looping `mask < 2^n - 1`**: the full set goes missing.
* **No size limit**: `1 << 64` overflows and the loop never runs (or never ends).

## Related lessons

* [Subsets (backtracking)](../../backtracking/subsets/README.md): the same set, pre-order.
* [Count set bits](../countsetbits/README.md): the size of each subset.
