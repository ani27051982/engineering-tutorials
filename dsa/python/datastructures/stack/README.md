# Stack (`Stack`)

## Concept
Last in, first out (LIFO): the element pushed most recently is the first one
popped. Think of a pile of plates. The top of the stack is the **end** of a
Python list because `append`/`pop()` at the end are O(1).

## When to use it
* Undo history, back buttons, matching brackets, evaluating expressions.
* Turning recursion into a loop (the explicit stack replaces the call stack; see
  the BST traversals and graph DFS in this repo).
* Reversing a sequence (see the integration test that reverses a queue).

## Complexity
All operations are O(1) (`push` amortised, because the list may resize).

## API
| Method | Returns | Errors |
|---|---|---|
| `push(x)` | `None` | |
| `pop()` | top element | `IndexError` when empty |
| `peek()` | top element, not removed | `IndexError` when empty |
| `size()` | `int` | |
| `is_empty()` | `bool` | |

## Usage
```python
from datastructures.stack import Stack

def balanced(text: str) -> bool:
    pairs = {")": "(", "]": "[", "}": "{"}
    stack: Stack[str] = Stack()
    for ch in text:
        if ch in "([{":
            stack.push(ch)
        elif ch in pairs:
            if stack.is_empty() or stack.pop() != pairs[ch]:
                return False
    return stack.is_empty()

assert balanced("{[()]}") and not balanced("(]")
```

## Common mistakes
* Using the *front* of a Python list as the top (`insert(0, x)` / `pop(0)` are O(n)).
* Returning `None` from `pop` on an empty stack: callers cannot tell "empty" from a stored `None`. Raise instead.
* Calling `pop` when you only wanted to look (`peek`).

## How to run
Run the demo in `main()` at the end of `stack.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.stack.stack
```
