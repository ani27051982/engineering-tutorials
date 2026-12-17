// Package floydwarshall implements the Floyd-Warshall all-pairs shortest
// paths algorithm.
//
// Author: Animesh Kumar Dubey
package floydwarshall

import (
	"errors"
	"fmt"

	"tutorials/dsa/algorithms/graphutil"
)

// ErrNegativeCycle is returned when the graph contains a cycle of negative
// total weight anywhere.
var ErrNegativeCycle = errors.New("negative cycle")

// FloydWarshall returns the n x n matrix of shortest distances: d[i][j] is
// the length of a shortest path from i to j, or nil when j is unreachable from
// i. d[i][i] is 0.
//
// Initialisation: d[i][i] = 0, every other pair "infinity" (unreachable);
// each edge [u, v, w] sets d[u][v] = min(d[u][v], w), and also d[v][u] when
// the graph is undirected. So parallel edges keep the cheapest, a positive
// self-loop never beats 0, and a negative self-loop makes d[u][u] < 0.
//
// Then, for each k = 0..n-1 (OUTERMOST loop), every pair (i, j) is allowed to
// route through k: d[i][j] = min(d[i][j], d[i][k] + d[k][j]). Invariant: after
// step k, d[i][j] is the shortest path whose intermediate vertices are all in
// {0..k}. That is why k must be the outer loop: with i or j outermost, a
// pair is finalised before all its useful intermediates have been considered.
// Unreachable entries are skipped, never added to.
//
// Afterwards a negative d[i][i] means a negative cycle through i. The whole
// call then fails, even if some vertices cannot reach that cycle: one simple
// rule instead of a partially meaningful matrix.
//
// Errors: the shared validation from graphutil; ErrNegativeCycle (wrapped).
//
// Complexity: O(V^3) time, O(V^2) space.
func FloydWarshall(n int, edges [][]int, directed bool) ([][]*int, error) {
	if _, err := graphutil.BuildAdjacency(n, edges, directed); err != nil {
		return nil, err // validates n and every edge
	}
	dist := make([][]int, n)
	reach := make([][]bool, n) // reach[i][j]: some path i -> j is known
	for i := range dist {
		dist[i], reach[i] = make([]int, n), make([]bool, n)
		reach[i][i] = true // dist[i][i] = 0
	}
	setMin := func(u, v, w int) {
		if !reach[u][v] || w < dist[u][v] {
			dist[u][v], reach[u][v] = w, true
		}
	}
	for _, e := range edges {
		w := graphutil.DefaultWeight
		if len(e) == 3 {
			w = e[2]
		}
		setMin(e[0], e[1], w)
		if !directed {
			setMin(e[1], e[0], w)
		}
	}

	for k := 0; k < n; k++ {
		for i := 0; i < n; i++ {
			if !reach[i][k] {
				continue // nothing to gain through k
			}
			for j := 0; j < n; j++ {
				if reach[k][j] {
					setMin(i, j, dist[i][k]+dist[k][j])
				}
			}
		}
	}

	for i := 0; i < n; i++ {
		if dist[i][i] < 0 {
			return nil, fmt.Errorf("%w through vertex %d", ErrNegativeCycle, i)
		}
	}
	out := make([][]*int, n)
	for i := range out {
		out[i] = make([]*int, n)
		for j := range out[i] {
			if reach[i][j] {
				d := dist[i][j]
				out[i][j] = &d
			}
		}
	}
	return out, nil
}
