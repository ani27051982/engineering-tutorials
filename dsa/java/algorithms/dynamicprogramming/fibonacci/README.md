# Fibonacci (`Fibonacci`)

`F(0) = 0`, `F(1) = 1`, `F(n) = F(n-1) + F(n-2)`. The textbook recursion makes about 1.6ⁿ calls
because it recomputes the same values again and again. Dynamic programming computes each `F(k)`
once. This lesson shows both styles of DP on the same problem.

## How it works
- **Top-down / memoisation** (`fibonacciMemo`): keep the natural recursion, but store each result
  in a `memo` array (`-1` = not computed yet; safe because every real `F(k) >= 0`). The first call
  for `F(k)` computes it, every later call is an O(1) lookup.
- **Bottom-up / tabulation** (`fibonacciBottomUp`): start from `F(0), F(1)` and step upward,
  keeping only the last two values. No recursion, O(1) memory.

## Complexity
| Method | Time | Space |
|---|---|---|
| naive recursion (not provided) | O(1.6ⁿ) | O(n) stack |
| `fibonacciMemo(n)` | O(n) | O(n) memo + stack |
| `fibonacciBottomUp(n)` | O(n) | O(1) |

## When to use it
- As the first example of the two DP styles: memoisation is easiest to write from a recurrence;
  tabulation avoids recursion and often shrinks memory.
- Valid range is `0 <= n <= 92` (`F(92)` is the largest that fits in a `long`); outside that,
  `IllegalArgumentException`. For larger n use `BigInteger` or matrix exponentiation (O(log n)).

## Usage
```java
import algorithms.dynamicprogramming.fibonacci.Fibonacci;

Fibonacci.fibonacciMemo(10);     // 55
Fibonacci.fibonacciBottomUp(70); // 190392490709135
```

## Common mistakes
- Computing with `double` (or Binet's formula): results above 2⁵³ lose precision. `F(70)` must
  be exact, and a regression test checks it.
- A memo sentinel that can also be a real answer (`0` here would break `F(0)`).
- Forgetting that the memoised version still recurses n deep.

## How to run
`Fibonacci` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.dynamicprogramming.fibonacci.Fibonacci
# or, without make:
mvn -q compile && java -cp target/classes algorithms.dynamicprogramming.fibonacci.Fibonacci
```
