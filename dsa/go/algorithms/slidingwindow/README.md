# Sliding window (Go)

Keep a contiguous window over a sequence and update its summary
incrementally as one end grows and the other shrinks, instead of
recomputing every window. Fixed-size windows move both ends together;
variable-size windows grow the right end and shrink the left end while a
condition holds. Each algorithm is its own package with code, unit tests, a
runnable `example_test.go` and a README.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Maximum sum subarray of size k | [`maxsumsubarray/`](maxsumsubarray/README.md) | largest sum of exactly k consecutive elements | O(n) | O(1) |
| Longest substring without repeating characters | [`longestsubstringwithoutrepeats/`](longestsubstringwithoutrepeats/README.md) | leftmost longest substring with distinct bytes | O(n) | O(1) |
| Minimum window substring | [`minimumwindowsubstring/`](minimumwindowsubstring/README.md) | leftmost shortest substring containing t with multiplicity | O(len(s) + len(t)) | O(1) |
