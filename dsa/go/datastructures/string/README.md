# Strings: builder and classic functions (Go)

Package `tutorials/dsa/datastructures/string`: `builder.go` (`Builder`),
`functions.go` (`ReverseWords`, `IsAnagram`, `RLEEncode`, `RLEDecode`,
`LongestCommonPrefix`), `string.go` (package doc, errors).

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/string/demo
```

The package name is the folder name, `string`. Because that is also Go's
built-in type, import it under another name:

```go
import dsstring "tutorials/dsa/datastructures/string"
```

Strings are treated as ASCII byte sequences (one byte per character).

## What it is

### Builder

Go strings are immutable, so `s += t` in a loop copies the whole string on
every step: O(n^2) for n appends. A **builder** keeps a growable byte buffer
with spare capacity and copies only the new characters (the idea behind
Java's `StringBuilder` and Go's `strings.Builder`).

```
capacity 16: [h e l l o _ _ _ _ _ _ _ _ _ _ _]  length 5
Append(" world, how are you") -> 24 > 16: capacity 32, copy once
```

The capacity starts at 16 and doubles (as often as needed) when
`length + k` would exceed it, on `Append` AND `Insert`; it never shrinks and
`Clear` keeps it. Doubling makes n appends cost O(n) in total (amortised
O(1) per character).

### Functions

| Function | Idea | Example |
|---|---|---|
| `ReverseWords(s)` | split on `' '`, drop empty words, reverse, join with one space | `"  the sky  is"` -> `"is sky the"` |
| `IsAnagram(a, b)` | one count table: +1 for a, -1 for b, all zero at the end | `"listen"`, `"silent"` -> true |
| `RLEEncode(s)` | each run as decimal count + character, counts of 1 included | `"aaabcc"` -> `"3a1b2c"` |
| `RLEDecode(s)` | parse `([1-9][0-9]* non-digit)*` | `"12a1b"` -> 12 a's + `"b"` |
| `LongestCommonPrefix(ss)` | shrink the first string against each other one | `flower, flow, flight` -> `"fl"` |

`IsAnagram` is case-sensitive and counts spaces and punctuation. `RLEEncode`
rejects digits (`ErrContainsDigit`), since "3" in the input would be
indistinguishable from a count. `RLEDecode` rejects a missing count, a zero
or leading-zero count and trailing digits (`ErrMalformedRLE`).

## Complexity

| Operation | Time |
|---|---|
| `Builder.Append(s)` | amortised O(len s) |
| `Builder.Insert`, `Delete` | O(n) (the tail moves) |
| `Builder.CharAt`, `Length`, `Capacity`, `Clear` | O(1) |
| `Builder.Reverse`, `String` | O(n) |
| `ReverseWords`, `RLEEncode` | O(n) |
| `RLEDecode` | O(n + output length) |
| `IsAnagram` | O(n) (vs O(n log n) by sorting) |
| `LongestCommonPrefix` | O(total length) |

## When to use it

* A builder whenever a string is assembled piece by piece in a loop. In real
  Go code use `strings.Builder` or `bytes.Buffer`.
* Run-length encoding for data with long runs (bitmaps, simple images); it
  doubles the size of data without runs.
* The functions are the standard warm-ups for string problems (two pointers,
  counting tables, careful parsing).

## API

```go
const InitialBuilderCapacity = 16
var ErrIndexOutOfRange, ErrContainsDigit, ErrMalformedRLE

func NewBuilder() *Builder
(b) Append(s string)
(b) Insert(i int, s string) error   // 0 <= i <= Length()
(b) Delete(start, end int) error    // removes [start, end)
(b) CharAt(i int) (byte, error)
(b) Reverse()
(b) Clear()                         // keeps the capacity
(b) Length() int
(b) Capacity() int
(b) String() string

func ReverseWords(s string) string
func IsAnagram(a, b string) bool
func RLEEncode(s string) (string, error)
func RLEDecode(s string) (string, error)
func LongestCommonPrefix(strs []string) string
```

## Usage

```go
b := dsstring.NewBuilder()
b.Append("hello")
_ = b.Insert(5, " world")
fmt.Println(b.String(), b.Capacity())     // hello world 16

enc, _ := dsstring.RLEEncode("aaabcc")
fmt.Println(enc)                           // 3a1b2c
fmt.Println(dsstring.ReverseWords(" a  b")) // b a
```

## Common mistakes

* **Checking capacity only in `Append`**: `Insert` lengthens the text too.
* **Growing by a fixed amount** instead of doubling: n appends become
  O(n^2) again.
* **Doubling an `int` without a limit**: where `int` has 32 bits, 2^30
  doubled is -2^31, doubled again it is 0, and the loop that waits for the
  capacity to be large enough never ends. `newCapacity` checks before it
  doubles.
* **`strings.Split` on " " without dropping empty fields**: runs of spaces
  turn into extra spaces in `ReverseWords` (or use `strings.Fields`, which
  also splits on tabs and newlines, a different contract).
* **RLE without counts of 1** (`"3ab"`): cannot be decoded unambiguously.
* **Reading one digit per count** when decoding: `"12a"` is twelve a's.
* **Anagram checks that ignore case or spaces** when the contract does not.

## Related lessons

* `datastructures/array`: the same doubling growth strategy.
* `datastructures/trie`: prefix queries over many strings.
* `algorithms/twopointers/validpalindrome`, `algorithms/stringmatching`,
  `algorithms/slidingwindow`: more string algorithms.
