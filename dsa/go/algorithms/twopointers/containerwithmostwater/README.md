# Container with most water (Go)

Package `tutorials/dsa/algorithms/twopointers/containerwithmostwater`, file
`max_area.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/twopointers/containerwithmostwater/demo
```

## What it is

`heights[i]` is a vertical line at `x = i`. Two lines `i < j` and the x-axis
form a container holding `(j - i) * min(heights[i], heights[j])` water.
Find the maximum.

## How it works

1. Start with the widest container: `i = 0`, `j = len - 1`.
2. Record its area.
3. Move the pointer at the **shorter** line inward (on a tie, either). Moving
   the taller one can never help: the width shrinks and the height is still
   capped by the shorter line.
4. Repeat while `i < j`.

## Complexity

O(n) time, O(1) space (versus O(n^2) for all pairs).

## When to use it

The classic example of a two-pointer proof: each step discards a line that
cannot be part of a better answer.

## API

```go
func MaxArea(heights []int) int // 0 for fewer than two lines
```

## Usage

```go
containerwithmostwater.MaxArea([]int{1, 8, 6, 2, 5, 4, 8, 3, 7}) // 49
```

## Common mistakes

* **Moving the taller line**: skips the real answer.
* **Using `max` instead of `min`** for the height: water spills over the
  shorter side.
* **Confusing it with "trapping rain water"**, which sums water over every
  position.
