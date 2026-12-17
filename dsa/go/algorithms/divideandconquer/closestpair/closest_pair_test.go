// Unit tests for closest_pair.go in the closestpair package.
//
// Author: Animesh Kumar Dubey

package closestpair

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

func bruteClosest(pts []Point) int {
	best := -1
	for i := range pts {
		for j := i + 1; j < len(pts); j++ {
			if d := dist2(pts[i], pts[j]); best < 0 || d < best {
				best = d
			}
		}
	}
	return best
}

func TestClosestPair(t *testing.T) {
	cases := []struct {
		name string
		pts  []Point
		want int
	}{
		{"two points", []Point{{0, 0}, {3, 4}}, 25},
		{"duplicates", []Point{{1, 1}, {5, 5}, {1, 1}}, 0},
		{"CLRS-like", []Point{{2, 3}, {12, 30}, {40, 50}, {5, 1}, {12, 10}, {3, 4}}, 2},
		// Halves are {0,0},{10,0},{20,0} | {21,0},{31,0},{41,0}: each half's
		// best is 100, the answer 1 straddles the split.
		{"pair straddles the split", []Point{{0, 0}, {10, 0}, {20, 0}, {21, 0}, {31, 0}, {41, 0}}, 1},
		{"same x", []Point{{0, 0}, {0, 5}, {0, 9}, {0, 20}}, 16},
		{"negative", []Point{{-1000, -1000}, {1000, 1000}, {-999, -1000}}, 1},
	}
	for _, c := range cases {
		orig := slices.Clone(c.pts)
		if got, err := ClosestPair(c.pts); err != nil || got != c.want {
			t.Errorf("%s: got %d, %v; want %d", c.name, got, err, c.want)
		}
		if !slices.Equal(orig, c.pts) {
			t.Errorf("%s: input was modified", c.name)
		}
	}
}

func TestClosestPairMatchesBruteForce(t *testing.T) {
	rng := rand.New(rand.NewSource(21))
	for trial := 0; trial < 300; trial++ {
		pts := make([]Point, 2+rng.Intn(60))
		for i := range pts {
			pts[i] = Point{rng.Intn(201) - 100, rng.Intn(201) - 100}
		}
		if got, _ := ClosestPair(pts); got != bruteClosest(pts) {
			t.Fatalf("%v: got %d, brute %d", pts, got, bruteClosest(pts))
		}
	}
}

func TestClosestPairTooFew(t *testing.T) {
	for _, pts := range [][]Point{nil, {{1, 2}}} {
		if _, err := ClosestPair(pts); !errors.Is(err, ErrTooFewPoints) {
			t.Errorf("ClosestPair(%v) error = %v", pts, err)
		}
	}
}
