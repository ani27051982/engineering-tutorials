# Power of two (`PowerOfTwo`)

`true` when `n` is `1, 2, 4, 8, …`, i.e. `2^k` for some `k >= 0`, in O(1).

## How it works
A power of two has exactly one set bit. `n & (n - 1)` clears the lowest set bit, so it is 0
exactly when `n` had at most one set bit. Zero has no set bit at all and negatives are never
powers of two, so test `n > 0` first:
```java
return n > 0 && (n & (n - 1)) == 0;
```

## Complexity
| Time | Space |
|---|---|
| O(1) | O(1) |

## When to use it
- Checking sizes for power-of-two buffers (hash tables, ring buffers, FFT, Strassen padding),
  where `x & (size - 1)` can then replace `x % size`.
- `Integer.bitCount(n) == 1` (for positive `n`) is an equally clear alternative.

## Usage
```java
import algorithms.bitmanipulation.poweroftwo.PowerOfTwo;

PowerOfTwo.isPowerOfTwo(1024);         // true
PowerOfTwo.isPowerOfTwo(0);            // false
PowerOfTwo.isPowerOfTwo(-2147483648L); // false
```
There are no error cases.

## Common mistakes
- `n & (n - 1) == 0` alone says 0 is a power of two.
- Operator precedence: in Java, C and JavaScript `==` binds tighter than `&`, so
  `n & (n - 1) == 0` is parsed as `n & ((n - 1) == 0)` (a compile error in Java, a silent bug in C/JS).

## How to run
`PowerOfTwo` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.bitmanipulation.poweroftwo.PowerOfTwo
# or, without make:
mvn -q compile && java -cp target/classes algorithms.bitmanipulation.poweroftwo.PowerOfTwo
```

## Related lessons
- [countsetbits](../countsetbits/README.md): the loop version of the same trick.
