//go:build integration

// Integration tests: datastructures rangequery bruteforce.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"testing"

	"tutorials/dsa/datastructures/rangequery"
)

// TestDSRangeQueryTreesAgreeWithBruteForce: the segment tree and the
// Fenwick tree must give the same range sums as a plain loop (and the
// segment tree the same minimum) through seeded random point updates.
func TestDSRangeQueryTreesAgreeWithBruteForce(t *testing.T) {
	rng := rand.New(rand.NewSource(41))
	for _, n := range []int{1, 2, 7, 11, 64, 100} {
		values := randomInts(int64(n), n, 200)
		for i := range values {
			values[i] -= 100 // negatives too
		}
		seg := rangequery.NewSegmentTree(values)
		fen := rangequery.NewFenwickTree(values)
		for step := 0; step < 300; step++ {
			i, v := rng.Intn(n), rng.Intn(200)-100
			if rng.Intn(2) == 0 {
				_ = seg.Update(i, v)
				_ = fen.Update(i, v)
				values[i] = v
			} else { // Fenwick adds; the segment tree assigns the new total
				_ = fen.Add(i, v)
				values[i] += v
				_ = seg.Update(i, values[i])
			}
			l := rng.Intn(n)
			r := l + rng.Intn(n-l)
			sum, low := 0, values[l]
			for _, x := range values[l : r+1] {
				sum += x
				low = min(low, x)
			}
			s1, _ := seg.RangeSum(l, r)
			s2, _ := fen.RangeSum(l, r)
			m1, _ := seg.RangeMin(l, r)
			if s1 != sum || s2 != sum || m1 != low {
				t.Fatalf("n=%d step %d [%d,%d]: segment %d/%d fenwick %d, want %d/%d", n, step, l, r, s1, m1, s2, sum, low)
			}
		}
	}
}
