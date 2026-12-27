// Mutable character buffer with doubling capacity, like a StringBuilder,
// supporting append, insert, delete, character access, reverse and clear.
//
// Author: Animesh Kumar Dubey

package string

import (
	"fmt"
	"math"
)

// InitialBuilderCapacity is the capacity of a new Builder.
const InitialBuilderCapacity = 16

// Builder is a mutable character buffer with an explicit capacity, the idea
// behind Java's StringBuilder and Go's strings.Builder: appending k
// characters copies only those k (amortised), whereas s += t copies all of
// s every time and makes a loop of appends quadratic.
//
// Invariants:
//   - len(buf) is the length and cap(buf) the capacity;
//   - the capacity is InitialBuilderCapacity times a power of two: when
//     length + k would exceed it, it doubles (repeatedly) until the text
//     fits (newCapacity has the one exception). It never shrinks; Clear
//     keeps it.
//
// The zero value is not ready to use; call NewBuilder.
type Builder struct {
	buf []byte
}

// NewBuilder returns an empty builder with capacity InitialBuilderCapacity.
func NewBuilder() *Builder {
	return &Builder{buf: make([]byte, 0, InitialBuilderCapacity)}
}

// newCapacity is the growth rule: current doubled until needed characters
// fit. Where doubling would pass math.MaxInt it returns needed itself. An int
// that wraps becomes negative, then 0, and 0 doubled stays 0, so the loop
// would never end. Only a 32-bit build can get there (a text over 1 GiB).
func newCapacity(current, needed int) int {
	for current < needed {
		if current > math.MaxInt/2 {
			return needed
		}
		current *= 2
	}
	return current
}

// reserve makes room for extra more bytes, doubling the capacity until they
// fit. It must run before EVERY operation that lengthens the text (Insert as
// well as Append).
func (b *Builder) reserve(extra int) {
	capacity := newCapacity(cap(b.buf), len(b.buf)+extra)
	if capacity != cap(b.buf) {
		bigger := make([]byte, len(b.buf), capacity)
		copy(bigger, b.buf)
		b.buf = bigger
	}
}

// Append adds s at the end.
//
// Complexity: amortised O(len(s)).
func (b *Builder) Append(s string) {
	b.reserve(len(s))
	b.buf = append(b.buf, s...) // fits: append will not reallocate
}

// Insert puts s before index i; i == Length() appends. ErrIndexOutOfRange
// unless 0 <= i <= Length().
//
// Complexity: O(n + len(s)): the tail moves right by len(s).
func (b *Builder) Insert(i int, s string) error {
	n := len(b.buf)
	if i < 0 || i > n {
		return fmt.Errorf("%w: insert at %d, length %d", ErrIndexOutOfRange, i, n)
	}
	b.reserve(len(s))
	b.buf = b.buf[:n+len(s)]
	copy(b.buf[i+len(s):], b.buf[i:n]) // copy handles the overlap
	copy(b.buf[i:], s)
	return nil
}

// Delete removes the characters in [start, end) (half-open).
// ErrIndexOutOfRange unless 0 <= start <= end <= Length().
//
// Complexity: O(n).
func (b *Builder) Delete(start, end int) error {
	if start < 0 || start > end || end > len(b.buf) {
		return fmt.Errorf("%w: delete [%d, %d), length %d", ErrIndexOutOfRange, start, end, len(b.buf))
	}
	b.buf = append(b.buf[:start], b.buf[end:]...)
	return nil
}

// CharAt returns the character at index i, or ErrIndexOutOfRange unless
// 0 <= i < Length().
//
// Complexity: O(1).
func (b *Builder) CharAt(i int) (byte, error) {
	if i < 0 || i >= len(b.buf) {
		return 0, fmt.Errorf("%w: index %d, length %d", ErrIndexOutOfRange, i, len(b.buf))
	}
	return b.buf[i], nil
}

// Reverse reverses the text in place with two pointers.
//
// Complexity: O(n).
func (b *Builder) Reverse() {
	for i, j := 0, len(b.buf)-1; i < j; i, j = i+1, j-1 {
		b.buf[i], b.buf[j] = b.buf[j], b.buf[i]
	}
}

// Clear empties the text and keeps the capacity.
//
// Complexity: O(1).
func (b *Builder) Clear() { b.buf = b.buf[:0] }

// Length returns the number of characters.
//
// Complexity: O(1).
func (b *Builder) Length() int { return len(b.buf) }

// Capacity returns how many characters fit before the buffer must grow.
//
// Complexity: O(1).
func (b *Builder) Capacity() int { return cap(b.buf) }

// String returns the text (a copy; later changes do not affect it).
//
// Complexity: O(n).
func (b *Builder) String() string { return string(b.buf) }
