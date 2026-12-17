# Valid palindrome (`ValidPalindrome`)

Does a string read the same forwards and backwards, considering only ASCII letters and digits
and ignoring case? `"A man, a plan, a canal: Panama"` does.

## How it works
1. `i = 0`, `j = length - 1`.
2. While `i < j`:
   - if `text[i]` is not an ASCII letter or digit, `i++`;
   - else if `text[j]` is not, `j--`;
   - else compare the two characters case-insensitively; a mismatch means "not a palindrome",
     otherwise move both pointers inward.
3. If the pointers meet, it is a palindrome. The empty string (and a string of only punctuation)
   is one.

## Complexity
| Time | Space |
|---|---|
| O(n) | O(1) (no cleaned copy of the string is built) |

## When to use it
- Palindrome checks with noise to ignore, without allocating a filtered copy.
- The inward two-pointer pattern in general: compare or swap mirrored positions (reversing an
  array in place, checking symmetric structures).

## Usage
```java
import algorithms.twopointers.validpalindrome.ValidPalindrome;

ValidPalindrome.isPalindrome("No 'x' in Nixon"); // true
ValidPalindrome.isPalindrome("race a car");      // false
```

## Common mistakes
- `Character.isLetterOrDigit` also accepts non-ASCII letters such as `é`; the contract here is
  ASCII only.
- Treating digits and letters as interchangeable after lower-casing (`"0P"` is not a palindrome).
- Building `text.toLowerCase().replaceAll(...)` and reversing it: correct but O(n) extra memory.

## How to run
`ValidPalindrome` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.twopointers.validpalindrome.ValidPalindrome
# or, without make:
mvn -q compile && java -cp target/classes algorithms.twopointers.validpalindrome.ValidPalindrome
```
