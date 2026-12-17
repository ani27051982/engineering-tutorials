# Stack (`Stack`)

Last in, first out (LIFO): the most recently pushed value is the first one popped.
Think of a pile of plates, the browser back button or the call stack.

File: [`stack.js`](stack.js)

## When to use it
- Undo history, matching brackets, evaluating expressions, iterative DFS,
  converting recursion into a loop.

## Complexity
All operations are O(1) (`push` is amortized O(1)); space O(n).

## API

| Method | Returns | Errors |
|---|---|---|
| `push(x)` | `undefined` | |
| `pop()` | top value, removed | `EmptyCollectionError` when empty |
| `peek()` | top value, kept | `EmptyCollectionError` when empty |
| `size()` | number | |
| `isEmpty()` | boolean | |

## Usage

```js
import { Stack } from './stack.js';

const s = new Stack();
s.push(1);
s.push(2);
s.peek();   // 2
s.pop();    // 2
s.size();   // 1
```

## Common mistakes
- Using the array's FRONT (`unshift`/`shift`): every operation becomes O(n).
- Relying on `Array#pop()` returning `undefined` for "empty": you can no longer store
  `undefined`, and bugs pass silently. This stack throws instead.

## How to run
`stack.js` ends with a small `main()` demo that prints each step. It runs only when the file
is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node datastructures/stack/stack.js
```
