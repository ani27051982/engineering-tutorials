# Stack (`ArrayStack<T>`)

Last in, first out (LIFO): `push` puts an element on top, `pop` takes the most recent one off.
Backed by a growable array whose **end** is the top, so no element ever shifts.

## When to use it
- Undo history, backtracking, matching brackets, evaluating expressions.
- Turning recursion into a loop (the call stack is a stack).
- In production Java use `ArrayDeque` (`push`/`pop`), not the legacy synchronised `java.util.Stack`.

## Complexity
| Operation | Time |
|---|---|
| `push` | amortised O(1) |
| `pop`, `peek`, `size`, `isEmpty` | O(1) |
| Space | O(n) |

## API
| Method | Behaviour |
|---|---|
| `push(x)` | add on top |
| `pop()` | remove and return the top; `NoSuchElementException` if empty |
| `peek()` | return the top without removing it; `NoSuchElementException` if empty |
| `size()`, `isEmpty()` | |

## Usage
```java
ArrayStack<Character> open = new ArrayStack<>();
for (char c : "([])".toCharArray()) {
    if (c == '(' || c == '[') open.push(c);
    else open.pop();   // a real checker also compares the pair, see the integration test
}
boolean balanced = open.isEmpty();
```

## Common mistakes
- Using the *front* of an array as the top (every push/pop becomes O(n)).
- Returning `null` from `pop` on an empty stack, which hides bugs; fail loudly instead.
- Keeping a reference in the vacated slot after `pop` (memory leak).

## How to run
`ArrayStack` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=datastructures.stack.ArrayStack
# or, without make:
mvn -q compile && java -cp target/classes datastructures.stack.ArrayStack
```
