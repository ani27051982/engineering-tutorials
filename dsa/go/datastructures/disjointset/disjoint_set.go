// Package disjointset implements a disjoint-set forest (union-find) on the
// elements 0..n-1, with union by rank and path compression.
//
// Each set is a tree whose root is the set's representative; parent[x]
// points towards the root. Union links one root under the other, Find walks
// up to the root. The two classic tricks keep the trees nearly flat:
//
//   - union by rank: hang the shorter tree under the taller one, so heights
//     grow only when two equally tall trees meet;
//   - path compression: after Find, point every node on the walked path
//     straight at the root.
//
// Together they make every operation O(alpha(n)) amortised, where alpha is
// the inverse Ackermann function (at most 4 for any realistic n).
//
// Author: Animesh Kumar Dubey
package disjointset

import (
	"errors"
	"fmt"
)

// Errors returned by New and the element operations. Wrapped with details,
// so compare with errors.Is.
var (
	ErrNegativeSize      = errors.New("element count must be >= 0")
	ErrElementOutOfRange = errors.New("element out of range")
)

// DisjointSet is a union-find structure on 0..n-1.
//
// Invariants:
//   - x is a root exactly when parent[x] == x;
//   - rank[r] is an upper bound on the height of r's tree, and only changes
//     while r is a root;
//   - setSize[r] is the size of the set rooted at r (meaningful at roots
//     only); sets is the number of roots.
type DisjointSet struct {
	parent  []int
	rank    []int
	setSize []int
	sets    int
}

// New returns n singleton sets {0}, {1}, ..., {n-1}, or ErrNegativeSize.
//
// Complexity: O(n).
func New(n int) (*DisjointSet, error) {
	if n < 0 {
		return nil, fmt.Errorf("%w: got %d", ErrNegativeSize, n)
	}
	d := &DisjointSet{parent: make([]int, n), rank: make([]int, n), setSize: make([]int, n), sets: n}
	for i := range d.parent {
		d.parent[i] = i
		d.setSize[i] = 1
	}
	return d, nil
}

func (d *DisjointSet) check(xs ...int) error {
	for _, x := range xs {
		if x < 0 || x >= len(d.parent) {
			return fmt.Errorf("%w: %d, valid range [0, %d)", ErrElementOutOfRange, x, len(d.parent))
		}
	}
	return nil
}

// Find returns the representative (root) of x's set, or
// ErrElementOutOfRange. It compresses the path in a second pass: every node
// walked over is pointed straight at the root. Compression never changes
// WHICH node is the root.
//
// Complexity: O(alpha(n)) amortised.
func (d *DisjointSet) Find(x int) (int, error) {
	if err := d.check(x); err != nil {
		return 0, err
	}
	root := x
	for d.parent[root] != root {
		root = d.parent[root]
	}
	for d.parent[x] != root {
		d.parent[x], x = root, d.parent[x]
	}
	return root, nil
}

// Union merges the sets of a and b and reports whether they were different
// (false: already together, nothing changes). The exact rule decides which
// root survives:
//
//	ra, rb := Find(a), Find(b)
//	rank[ra] < rank[rb]: ra goes under rb
//	rank[ra] > rank[rb]: rb goes under ra
//	equal ranks:         rb goes under ra (the FIRST argument's root wins)
//	                     and rank[ra] grows by one, the only time a rank grows
//
// Complexity: O(alpha(n)) amortised.
func (d *DisjointSet) Union(a, b int) (bool, error) {
	if err := d.check(a, b); err != nil {
		return false, err
	}
	ra, _ := d.Find(a)
	rb, _ := d.Find(b)
	if ra == rb {
		return false, nil
	}
	switch {
	case d.rank[ra] < d.rank[rb]:
		ra, rb = rb, ra // from here on, ra is the root that stays a root
	case d.rank[ra] == d.rank[rb]:
		d.rank[ra]++
	}
	d.parent[rb] = ra
	d.setSize[ra] += d.setSize[rb]
	d.sets--
	return true, nil
}

// Connected reports whether a and b are in the same set.
//
// Complexity: O(alpha(n)) amortised.
func (d *DisjointSet) Connected(a, b int) (bool, error) {
	if err := d.check(a, b); err != nil {
		return false, err
	}
	ra, _ := d.Find(a)
	rb, _ := d.Find(b)
	return ra == rb, nil
}

// Count returns the number of sets.
//
// Complexity: O(1).
func (d *DisjointSet) Count() int { return d.sets }

// SizeOf returns the number of elements in x's set.
//
// Complexity: O(alpha(n)) amortised.
func (d *DisjointSet) SizeOf(x int) (int, error) {
	r, err := d.Find(x)
	if err != nil {
		return 0, err
	}
	return d.setSize[r], nil
}

// Groups returns every set as an ascending slice, the sets ordered by their
// smallest element (never nil). Scanning x = 0..n-1 in order produces both
// orders without a sort: each set is created when its smallest element is
// met, and its members are appended in ascending order.
//
// Complexity: O(n alpha(n)).
func (d *DisjointSet) Groups() [][]int {
	out := [][]int{}
	index := map[int]int{} // root -> position in out
	for x := range d.parent {
		r, _ := d.Find(x)
		i, ok := index[r]
		if !ok {
			i = len(out)
			index[r] = i
			out = append(out, []int{})
		}
		out[i] = append(out[i], x)
	}
	return out
}
