# Dynamic array (Go)

Package `tutorials/dsa/datastructures/array`, file `dynamic_array.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/array/demo
```

## What it is

A dynamic array stores elements in one contiguous block of memory and grows
by allocating a bigger block and copying when it is full. Go's own slices with
`append` are dynamic arrays; this lesson re-implements the idea so that the
growth policy is visible.

Policy shared by all six languages: **capacity starts at 4, doubles when a
write finds the array full, and never shrinks.**

## When to use it

* You need fast access by index and mostly add at the end.
* You iterate a lot: contiguous memory is cache-friendly.
* Avoid it when you insert or delete near the front often (every element
  after the position has to shift); consider a linked list or a deque.

## Complexity

| Operation | Time | Notes |
|---|---|---|
| `Push` | amortised O(1) | O(n) on the push that triggers a doubling |
| `Get`, `Set`, `Size`, `Capacity` | O(1) | |
| `Insert(i, x)` | O(n - i) | plus O(n) if it grows |
| `Remove(i)` | O(n - i) | |
| `IndexOf`, `ToSlice` | O(n) | |

Why doubling gives amortised O(1): after a copy of n elements there are n
free slots, so the copy cost is spread over the next n pushes.

`append` is less generous for large slices. Since Go 1.18 it doubles the
capacity while it is below 256 elements; above that each step adds
`(cap + 3*256) / 4`, which slides from 2x towards 1.25x, and the result is
rounded up to the allocator's next size class. Any factor above 1 still gives
amortised O(1): with factor f the copies add up to at most about
n * f / (f - 1), so 2n for doubling and 5n for 1.25x, in exchange for less
unused memory. The rule is an implementation detail (`nextslicecap` in
`runtime/slice.go`), not part of the language specification.

## API

```go
func New[T comparable]() *DynamicArray[T]
func (a *DynamicArray[T]) Push(x T)
func (a *DynamicArray[T]) Get(i int) (T, error)
func (a *DynamicArray[T]) Set(i int, x T) error
func (a *DynamicArray[T]) Insert(i int, x T) error   // 0 <= i <= Size()
func (a *DynamicArray[T]) Remove(i int) (T, error)    // returns the removed value
func (a *DynamicArray[T]) IndexOf(x T) int            // -1 if absent
func (a *DynamicArray[T]) Size() int
func (a *DynamicArray[T]) Capacity() int
func (a *DynamicArray[T]) ToSlice() []T               // copy, never nil

var ErrIndexOutOfRange // wrapped; test with errors.Is
```

## Usage

```go
a := array.New[int]()
for i := 1; i <= 5; i++ {
    a.Push(i * 10)
}
fmt.Println(a.ToSlice(), a.Capacity()) // [10 20 30 40 50] 8

if _, err := a.Get(99); errors.Is(err, array.ErrIndexOutOfRange) {
    fmt.Println("no such index")
}
```

## Common mistakes

* **Growing by a constant** (say +10) instead of a factor: pushes become O(n)
  each and n pushes cost O(n^2).
* **Growing before validating the index** in `Insert`: a failed insert then
  changes the capacity. Validate first.
* **Not clearing the vacated slot** in `Remove`. The backing array still
  holds the old value; if it is a pointer the garbage collector cannot free
  what it points to.
* **Returning the internal slice** from `ToSlice`: callers could then change
  the array behind its back. Return a copy.
* **Off-by-one on `Insert`**: `Insert(Size(), x)` is valid (it appends),
  while `Get(Size())` is not.
