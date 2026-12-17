# Dynamic array (`DynamicArray<T>`)

A growable array: elements sit next to each other in one backing array, and when it is full
the array is replaced by one **twice** as large. This is how `java.util.ArrayList`, Python's
`list` and Go slices work.

## When to use it
- You need fast access by index and mostly add at the end.
- You iterate a lot: contiguous memory is cache friendly.
- Avoid it when you insert or remove at the front or middle often (every later element shifts).

## Complexity
| Operation | Time | Notes |
|---|---|---|
| `get`, `set`, `size`, `capacity` | O(1) | |
| `push` | amortised O(1) | an occasional O(n) copy when full |
| `insert(i, x)`, `remove(i)` | O(n) | shifts the tail |
| `indexOf`, `toList` | O(n) | |
| Space | O(capacity) | capacity ≤ 2 × size (once grown) |

Why doubling gives amortised O(1): to reach n elements we copy 4 + 8 + 16 + … < 2n elements in
total, so each push pays for at most two copies on average. Growing by a fixed step (+10) would
make the total copying O(n²).

## API
| Method | Behaviour |
|---|---|
| `push(x)` | append |
| `get(i)` / `set(i, x)` | `0 <= i < size`, else `IndexOutOfBoundsException` |
| `insert(i, x)` | `0 <= i <= size` (`i == size` appends) |
| `remove(i)` | returns the removed element |
| `indexOf(x)` | first index or `-1` |
| `size()`, `capacity()`, `toList()` | capacity starts at 4, doubles, never shrinks |

## Usage
```java
DynamicArray<String> names = new DynamicArray<>();
names.push("Ada");
names.push("Linus");
names.insert(1, "Grace");     // [Ada, Grace, Linus]
String removed = names.remove(0); // "Ada"
int at = names.indexOf("Linus");  // 1
```

## Common mistakes
- Growing *after* writing (writing past the end) or growing in `push` but forgetting `insert`.
- Off-by-one on `insert`: the valid range is `0..=size`, one more than `get`.
- Not nulling the vacated slot on `remove`, which keeps objects alive (a memory leak in Java).
- Growing before validating the index, so a failed `insert` still changes the capacity.

## How to run
`DynamicArray` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=datastructures.array.DynamicArray
# or, without make:
mvn -q compile && java -cp target/classes datastructures.array.DynamicArray
```
