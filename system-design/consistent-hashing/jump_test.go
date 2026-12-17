// Unit tests for jump.go in the consistent-hashing package.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"testing"
)

// Values computed with the C++ code from the paper ("A Fast, Minimal
// Memory, Consistent Hash Algorithm", Lamping and Veach).
func TestJumpHashMatchesThePaper(t *testing.T) {
	cases := []struct {
		key     uint64
		buckets int
		want    int
	}{{0, 1, 0}, {1, 10, 6}, {0xdeadbeef, 1000, 285}, {256, 1024, 520}}
	for _, c := range cases {
		if got := JumpHash(c.key, c.buckets); got != c.want {
			t.Fatalf("JumpHash(%d, %d) = %d, want %d", c.key, c.buckets, got, c.want)
		}
	}
	if JumpHash(42, 0) != -1 || JumpHash(42, -3) != -1 {
		t.Fatal("bad bucket count must return -1")
	}
}

// Growing from n to n+1 buckets, a key either stays or moves to bucket n.
func TestJumpHashOnlyMovesKeysToTheNewBucket(t *testing.T) {
	for _, k := range keys(2000) {
		h := Hash64(k)
		prev := JumpHash(h, 1)
		for n := 2; n <= 20; n++ {
			b := JumpHash(h, n)
			if b != prev && b != n-1 {
				t.Fatalf("%s moved from %d to %d when growing to %d", k, prev, b, n)
			}
			prev = b
		}
	}
}

func TestJumpSpreadsEvenly(t *testing.T) {
	nodes := []string{"a", "b", "c", "d"}
	s, err := MeasureSpread(NewJump(nodes...), nodes, keys(10000))
	if err != nil || s.MaxOverMeanPermille > 1060 {
		t.Fatalf("%+v %v", s, err)
	}
	if _, err := NewJump().Get("k"); !errors.Is(err, ErrEmptyRing) {
		t.Fatalf("empty: %v", err)
	}
}
