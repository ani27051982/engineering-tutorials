// Package bellmanford implements the Bellman-Ford single-source shortest
// paths algorithm, which allows negative edge weights.
//
// Author: Animesh Kumar Dubey
package bellmanford

import (
	"errors"
	"fmt"

	"tutorials/dsa/algorithms/graphutil"
)

// ErrNegativeCycle is returned when a cycle of negative total weight can be
// reached from the source: distances through it have no minimum.
var ErrNegativeCycle = errors.New("negative cycle reachable from the source")

// arc is one directed edge u -> v with weight w.
type arc struct{ u, v, w int }

// BellmanFord returns the shortest distance from source to every vertex.
// dist[v] is nil when v cannot be reached. (-1 cannot mark "unreachable" here
// as it does in Dijkstra: with negative weights, -1 is a real distance.)
//
// Edges are [u, v] (weight 1) or [u, v, w]; when directed is false each edge
// is usable both ways, so a negative undirected edge u-v is itself a negative
// cycle u -> v -> u.
//
// It relaxes every arc in edge order, up to n-1 rounds: after round k, dist
// is at most the length of the shortest path that uses at most k edges, and a
// shortest path without a negative cycle has at most n-1 edges. A round that
// changes nothing ends early. An arc is never relaxed from a vertex that is
// still unreachable ("infinity plus a negative weight" is not a distance).
// One more round that could still improve a distance proves there is a
// negative cycle reachable from the source. A negative cycle the source
// cannot reach is ignored; its vertices simply stay nil.
//
// Errors: the shared validation from graphutil (n, edges, source);
// ErrNegativeCycle (wrapped).
//
// Complexity: O(V * E) time, O(V + E) space.
func BellmanFord(n int, edges [][]int, directed bool, source int) ([]*int, error) {
	if _, err := graphutil.BuildAdjacency(n, edges, directed); err != nil {
		return nil, err // validates n and every edge
	}
	if err := graphutil.CheckVertex(n, source); err != nil {
		return nil, err
	}
	arcs := make([]arc, 0, 2*len(edges))
	for _, e := range edges {
		w := graphutil.DefaultWeight
		if len(e) == 3 {
			w = e[2]
		}
		arcs = append(arcs, arc{e[0], e[1], w})
		if !directed {
			arcs = append(arcs, arc{e[1], e[0], w})
		}
	}

	dist := make([]int, n)
	reached := make([]bool, n)
	dist[source], reached[source] = 0, true
	// relax runs one round over all arcs and reports whether anything improved.
	relax := func() bool {
		changed := false
		for _, a := range arcs {
			if reached[a.u] && (!reached[a.v] || dist[a.u]+a.w < dist[a.v]) {
				dist[a.v], reached[a.v] = dist[a.u]+a.w, true
				changed = true
			}
		}
		return changed
	}
	for round := 1; round < n; round++ {
		if !relax() {
			break
		}
	}
	if relax() {
		return nil, fmt.Errorf("%w (source %d)", ErrNegativeCycle, source)
	}

	out := make([]*int, n)
	for v := range out {
		if reached[v] {
			d := dist[v]
			out[v] = &d
		}
	}
	return out, nil
}
