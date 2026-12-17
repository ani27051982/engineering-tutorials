// Package kosaraju finds the strongly connected components of a directed
// graph with Kosaraju's two-pass algorithm.
//
// Author: Animesh Kumar Dubey
package kosaraju

import (
	"tutorials/dsa/algorithms/graphutil"
	"tutorials/dsa/algorithms/graphutil/groups"
)

// Kosaraju returns the strongly connected components (SCCs) of the directed
// graph with vertices 0..n-1: maximal groups in which every vertex can reach
// every other. Weights are ignored; a self-loop does not merge anything.
// The result is normalised (each group sorted, groups ordered by their
// smallest vertex); n = 0 gives [].
//
// Pass 1: DFS from every unvisited vertex 0..n-1 on the original graph,
// recording vertices in the order they FINISH.
// Pass 2: on the TRANSPOSED graph (every edge reversed), DFS from each
// unassigned vertex in DECREASING finish time; each DFS tree is one SCC.
//
// Why it works: the vertex that finishes last lies in a "source" component of
// the component graph (nothing outside it reaches it). In the transposed graph
// that component becomes a sink, so a DFS from it collects exactly that
// component and cannot leak into others. Removing it, the next unassigned
// vertex by finish time is again in a source component of what is left, and
// so on. Running pass 2 on the ORIGINAL graph would leak into every component
// reachable downstream.
//
// Errors: the shared validation from graphutil.
//
// Complexity: O(V + E) time and space (two DFS passes plus the transposed
// adjacency lists).
func Kosaraju(n int, edges [][]int) ([][]int, error) {
	adj, err := graphutil.BuildAdjacency(n, edges, true)
	if err != nil {
		return nil, err
	}
	reversed := make([][]int, n)
	for u, out := range adj {
		for _, e := range out {
			reversed[e.To] = append(reversed[e.To], u)
		}
	}

	seen := make([]bool, n)
	finish := make([]int, 0, n)
	var first func(u int)
	first = func(u int) {
		seen[u] = true
		for _, e := range adj[u] {
			if !seen[e.To] {
				first(e.To)
			}
		}
		finish = append(finish, u) // post-order: after all descendants
	}
	for s := 0; s < n; s++ {
		if !seen[s] {
			first(s)
		}
	}

	assigned := make([]bool, n)
	var components [][]int
	var second func(u int, group []int) []int
	second = func(u int, group []int) []int {
		assigned[u] = true
		group = append(group, u)
		for _, v := range reversed[u] {
			if !assigned[v] {
				group = second(v, group)
			}
		}
		return group
	}
	for i := len(finish) - 1; i >= 0; i-- { // decreasing finish time
		if u := finish[i]; !assigned[u] {
			components = append(components, second(u, nil))
		}
	}
	return groups.Normalise(components), nil
}
