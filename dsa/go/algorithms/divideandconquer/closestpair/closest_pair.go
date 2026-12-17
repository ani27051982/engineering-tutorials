// Package closestpair finds the smallest distance between two points in the
// plane with the classic O(n log n) divide-and-conquer algorithm.
//
// Author: Animesh Kumar Dubey
package closestpair

import (
	"errors"
	"fmt"
	"sort"
)

// ErrTooFewPoints is returned (wrapped) for fewer than two points.
var ErrTooFewPoints = errors.New("need at least two points")

// Point is an integer point (x, y).
type Point = [2]int

// dist2 is the SQUARED Euclidean distance: exact in integers, and it orders
// pairs exactly like the real distance, so no square root is ever needed.
func dist2(p, q Point) int {
	dx, dy := p[0]-q[0], p[1]-q[1]
	return dx*dx + dy*dy
}

// ClosestPair returns the squared Euclidean distance between the two
// closest points. Duplicate points give 0. points is not modified.
//
//  1. Sort a copy by x (then y).
//  2. Recurse on the left and right halves; best = min of the two answers.
//     Ranges of at most 3 points are solved by brute force.
//  3. A closer pair must straddle the split line x = midX, with both points
//     inside the strip (x - midX)^2 < best. Sort the strip by y and compare
//     each point only with the following ones while (dy)^2 < best; a packing
//     argument shows that is at most a constant number (7) of neighbours.
//
// Sorting the strip in every call costs O(n log n) per level, so this
// version is O(n log^2 n); merging by y during the recursion (as merge sort
// does) brings it to O(n log n). Coordinates must be small enough that the
// squared distance fits in an int (the fixtures use |coord| <= 1000).
//
// Complexity: O(n log^2 n) time as written, O(n log n) with the y-merge;
// O(n) space.
func ClosestPair(points []Point) (int, error) {
	if len(points) < 2 {
		return 0, fmt.Errorf("%w: got %d", ErrTooFewPoints, len(points))
	}
	pts := append([]Point{}, points...)
	sort.Slice(pts, func(i, j int) bool {
		if pts[i][0] != pts[j][0] {
			return pts[i][0] < pts[j][0]
		}
		return pts[i][1] < pts[j][1]
	})
	return closest(pts), nil
}

// closest solves pts (sorted by x, at least 2 points).
func closest(pts []Point) int {
	if len(pts) <= 3 {
		best := dist2(pts[0], pts[1])
		for i := range pts {
			for j := i + 1; j < len(pts); j++ {
				best = min(best, dist2(pts[i], pts[j]))
			}
		}
		return best
	}
	mid := len(pts) / 2
	midX := pts[mid][0]
	best := min(closest(pts[:mid]), closest(pts[mid:]))
	strip := make([]Point, 0, len(pts))
	for _, p := range pts {
		if dx := p[0] - midX; dx*dx < best {
			strip = append(strip, p)
		}
	}
	sort.Slice(strip, func(i, j int) bool { return strip[i][1] < strip[j][1] })
	for i := range strip {
		for j := i + 1; j < len(strip); j++ {
			if dy := strip[j][1] - strip[i][1]; dy*dy >= best {
				break // every later point is even further away in y
			}
			best = min(best, dist2(strip[i], strip[j]))
		}
	}
	return best
}
