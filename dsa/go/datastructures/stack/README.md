# Stack (Go)

Package `tutorials/dsa/datastructures/stack`, file `stack.go`.

## What it is

A last-in, first-out (LIFO) container: the last value pushed is the first one
popped, like a stack of plates. This implementation keeps the values in a Go
slice whose **end** is the top of the stack.

## When to use it

* Undo history, back buttons.
* Matching brackets, evaluating expressions (shunting-yard, RPN).
* Turning a recursive algorithm into an iterative one (an explicit call
  stack), for example iterative DFS.

## Complexity

| Operation | Time |
|---|---|
| `Push` | amortised O(1) (append may reallocate) |
| `Pop`, `Peek`, `Size`, `IsEmpty` | O(1) |

Space: O(n).

## API

```go
func New[T any]() *Stack[T]          // the zero value also works
func (s *Stack[T]) Push(x T)
func (s *Stack[T]) Pop() (T, error)  // ErrEmpty on an empty stack
func (s *Stack[T]) Peek() (T, error) // ErrEmpty on an empty stack
func (s *Stack[T]) Size() int
func (s *Stack[T]) IsEmpty() bool

var ErrEmpty
```

## Usage

```go
s := stack.New[rune]()
for _, r := range "({[" {
    s.Push(r)
}
top, _ := s.Pop()
fmt.Println(string(top), s.Size()) // [ 2
```

The package example (`example_test.go`) checks balanced brackets.

## Common mistakes

* **Using the front of the slice as the top.** Inserting at index 0 shifts
  every element, so each push becomes O(n).
* **Ignoring the error from `Pop`.** In Go there is no exception: an empty
  stack returns the zero value and `ErrEmpty`, and silently using that zero
  value hides the bug.
* **Not clearing the popped slot.** Re-slicing `items[:n-1]` keeps the old
  value in the backing array; for pointer types that is a memory leak until
  the slot is overwritten.
