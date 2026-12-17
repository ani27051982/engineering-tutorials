# Count set bits (`CountSetBits`)

The number of 1 bits in the binary form of `n` (the *population count*, "Hamming weight"),
for `0 <= n < 2^31`.

## How it works
`n - 1` turns the lowest set bit of `n` into 0 and every 0 below it into 1. So `n & (n - 1)` is
`n` with its lowest set bit cleared:
```
n       = 1011 0100
n - 1   = 1011 0011
n&(n-1) = 1011 0000
```
Repeat until `n` is 0 and count the steps (Brian Kernighan's trick). The loop runs once per
**set** bit, not once per bit position. The range is checked first, so negative inputs are
rejected instead of being processed in two's complement.

## Complexity
| Time | Space |
|---|---|
| O(number of set bits) ≤ 31 iterations | O(1) |

## When to use it
- Hamming distance (`countSetBits(a ^ b)`), the size of a bitmask subset, parity checks.
- In production use `Integer.bitCount` / `Long.bitCount`, which the JIT turns into one `POPCNT`
  instruction.

## Usage
```java
import algorithms.bitmanipulation.countsetbits.CountSetBits;

CountSetBits.countSetBits(11);            // 3 (1011)
CountSetBits.countSetBits(2147483647L);   // 31
```
`n < 0` or `n >= 2^31` throws `IllegalArgumentException`.

## Common mistakes
- Shifting a negative number right with `>>` while testing `n != 0`: the sign bit keeps being
  copied in, so the loop never ends (use `>>>` or reject negatives).
- Looping over all 32 positions when only the set bits matter.

## How to run
`CountSetBits` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.bitmanipulation.countsetbits.CountSetBits
# or, without make:
mvn -q compile && java -cp target/classes algorithms.bitmanipulation.countsetbits.CountSetBits
```

## Related lessons
- [poweroftwo](../poweroftwo/README.md): the same `n & (n - 1)` trick, used once.
- [bitmasksubsets](../bitmasksubsets/README.md): the popcount of a mask is its subset size.
