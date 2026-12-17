# Dynamic array (`DynamicArray`)

## Concept
A dynamic array stores elements in one contiguous block of memory and grows by
allocating a **bigger block and copying** when the block is full. Python's own
`list` works this way; here the backing store is a fixed-length list we never
`append` to, so every resize is visible in the code.

Growth policy (shared by all six languages): capacity starts at **4**, **doubles**
when a write would overflow, and **never shrinks**.

## When to use it
* You need fast access by index and mostly add at the end.
* You want cache-friendly, compact storage.
* Avoid it when you insert or delete at the front a lot (use a linked list or a deque).

## Complexity
| Operation | Time | Notes |
|---|---|---|
| `get`, `set`, `size`, `capacity` | O(1) | |
| `push` | amortised O(1) | O(n) on the push that triggers a resize |
| `insert(i, x)`, `remove(i)` | O(n) | elements after `i` shift |
| `index_of(x)` | O(n) | linear scan |

Why amortised O(1)? With doubling, n pushes copy at most 4 + 8 + ... + n < 2n
elements in total, i.e. a constant amount of copying per push.

## API
| Method | Returns | Errors |
|---|---|---|
| `push(x)` | `None` | |
| `get(i)` | element | `IndexError` if `i` not in `[0, size)` |
| `set(i, x)` | `None` | `IndexError` if `i` not in `[0, size)` |
| `insert(i, x)` | `None` | `IndexError` if `i` not in `[0, size]` |
| `remove(i)` | removed element | `IndexError` if `i` not in `[0, size)` |
| `index_of(x)` | first index or `-1` | |
| `size()`, `capacity()` | `int` | |
| `to_list()` | new `list` | |

## Usage
```python
from datastructures.array import DynamicArray

arr: DynamicArray[int] = DynamicArray()
for x in range(5):
    arr.push(x)          # the 5th push grows capacity 4 -> 8
arr.insert(0, -1)        # [-1, 0, 1, 2, 3, 4]
assert arr.remove(1) == 0
assert arr.capacity() == 8 and arr.index_of(4) == 4
```

## Common mistakes
* Growing by a constant (`+10`) instead of a factor: pushes become O(n) each.
* Shifting right while walking **forwards** during `insert`: every element is overwritten by its neighbour.
* Accepting negative indexes because the backing Python list does; this array rejects them.
* Forgetting that `insert` allows `i == size` (append) while `get`/`set`/`remove` do not.
* Leaving the freed slot pointing at the removed object (a small memory leak in long-lived arrays).

## How to run
Run the demo in `main()` at the end of `dynamic_array.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.array.dynamic_array
```
