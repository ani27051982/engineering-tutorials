# Dynamic array (`DynamicArray`)

A growable array: a fixed-size backing store that is replaced by one twice as
large whenever it fills up. This is what `ArrayList` (Java), `list` (Python),
`Vec` (Rust) and JavaScript's own `Array` do behind the scenes. We pre-allocate
the backing store so the growth is visible instead of hidden by the engine.

File: [`dynamic-array.js`](dynamic-array.js)

## When to use it
- You need indexed access (`get(i)`) in O(1) and mostly append at the end.
- You want contiguous, cache-friendly storage.
- Avoid it when you insert or remove at the front a lot (use a linked list or a queue).

## Complexity

| Operation | Time | Notes |
|---|---|---|
| `push` | O(1) amortized | a resize copies n items, but only after n cheap pushes |
| `get`, `set`, `size`, `capacity` | O(1) | |
| `insert(i, x)`, `remove(i)` | O(n) | shifts the elements after `i` |
| `indexOf` | O(n) | linear scan, `===` equality |
| Space | O(capacity) | capacity starts at 4, doubles, never shrinks |

## API

| Method | Returns | Errors |
|---|---|---|
| `new DynamicArray()` / `DynamicArray.from(iterable)` | array | |
| `push(x)` | `undefined` | |
| `get(i)` / `set(i, x)` | value / `undefined` | `RangeError` unless `0 <= i < size` |
| `insert(i, x)` | `undefined` | `RangeError` unless `0 <= i <= size` |
| `remove(i)` | removed value | `RangeError` unless `0 <= i < size` |
| `indexOf(x)` | index or `-1` | |
| `size()`, `capacity()`, `toList()` | number, number, copy as plain array | |

The class is also iterable (`[...array]`, `for...of`).

## Usage

```js
import { DynamicArray } from './dynamic-array.js';

const a = new DynamicArray();
for (let i = 0; i < 5; i += 1) a.push(i * 10);
a.capacity();      // 8 (grew from 4 on the fifth push)
a.insert(0, -10);  // [-10, 0, 10, 20, 30, 40]
a.remove(1);       // 0
a.indexOf(30);     // 3
```

## Common mistakes
- Growing by a constant (+10) instead of a factor: pushes become O(n) each, O(n^2) total.
- In `insert`, shifting left-to-right overwrites elements before they are moved; go right-to-left.
- Forgetting that `insert(size, x)` is legal (it appends), while `get(size)` is not.
- Not clearing the vacated slot after `remove`, which keeps the object alive for the garbage collector.

## How to run
`dynamic-array.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node datastructures/array/dynamic-array.js
```
