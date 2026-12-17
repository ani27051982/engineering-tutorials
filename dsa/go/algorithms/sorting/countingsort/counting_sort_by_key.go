// Generic stable counting sort that orders records by a small-range integer key
// using prefix sums and a right-to-left placement pass.
//
// Author: Animesh Kumar Dubey

package countingsort

// CountingSortByKey sorts elements by a small-range integer key and is
// STABLE: elements with equal keys keep their input order.
//
// CountingSort can just write each value count times, but records carry more
// than their key, so here every element is moved to its final slot:
//
//  1. counts[k - min] = how many elements have key k;
//  2. prefix sums turn counts[i] into one past the LAST slot for key min + i;
//  3. walk the input from RIGHT to LEFT, decrement the slot counter of each
//     element's key and put the element there.
//
// Step 3 fills each key's slots from the back while reading the input from the
// back, so the last element with a key lands in that key's last slot and the
// first one in its first slot: input order is kept. Walking left to right with
// these end positions would reverse every group of equal keys.
//
// Complexity: O(n + k) time and space, k = max key - min key + 1. Only for
// keys from a small range.
func CountingSortByKey[T any](xs []T, key func(T) int) []T {
	out := make([]T, len(xs)) // never nil
	if len(xs) == 0 {
		return out
	}
	lo, hi := key(xs[0]), key(xs[0])
	for _, x := range xs {
		lo, hi = min(lo, key(x)), max(hi, key(x))
	}
	counts := make([]int, hi-lo+1)
	for _, x := range xs {
		counts[key(x)-lo]++
	}
	for i := 1; i < len(counts); i++ {
		counts[i] += counts[i-1] // now: one past the last slot of key lo+i
	}
	for i := len(xs) - 1; i >= 0; i-- { // right to left: this is what keeps it stable
		k := key(xs[i]) - lo
		counts[k]--
		out[counts[k]] = xs[i]
	}
	return out
}
