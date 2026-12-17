// Package tarjan finds the strongly connected components of a directed graph
// with Tarjan's single-pass low-link algorithm.
//
// Author: Animesh Kumar Dubey
package tarjan

import (
	"tutorials/dsa/algorithms/graphutil"
	"tutorials/dsa/algorithms/graphutil/groups"
)

// Tarjan returns the strongly connected components (SCCs) of the directed
// graph with vertices 0..n-1, normalised like kosaraju.Kosaraju (each group
// sorted, groups ordered by their smallest vertex; n = 0 gives []). Weights
// are ignored; a self-loop does not merge anything.
//
// One DFS (started from every unvisited vertex 0..n-1) gives each vertex:
//
//   - index[u]: its discovery number (0, 1, 2, ...);
//   - low[u]: the smallest index reachable from u's DFS subtree using tree
//     edges plus at most one edge to a vertex that is STILL ON THE STACK.
//
// Every visited vertex is pushed on an explicit stack and stays there until
// its whole SCC is found. When u finishes with low[u] == index[u], nothing in
// its subtree reaches above u, so u is the root (first discovered vertex) of
// an SCC: pop the stack down to u, and those vertices are the component.
//
// The "still on the stack" condition matters: an edge to a vertex that is
// already in a finished SCC is a cross edge into another component, and
// letting it lower low[u] would wrongly merge the two.
//
// Errors: the shared validation from graphutil.
//
// Complexity: O(V + E) time, O(V) extra space besides the adjacency lists;
// a single DFS and no transposed graph.
func Tarjan(n int, edges [][]int) ([][]int, error) {
	adj, err := graphutil.BuildAdjacency(n, edges, true)
	if err != nil {
		return nil, err
	}
	index := make([]int, n)
	for i := range index {
		index[i] = -1 // undiscovered
	}
	low := make([]int, n)
	onStack := make([]bool, n)
	stack := make([]int, 0, n)
	counter := 0
	var components [][]int

	var visit func(u int)
	visit = func(u int) {
		index[u], low[u] = counter, counter
		counter++
		stack = append(stack, u)
		onStack[u] = true
		for _, e := range adj[u] {
			v := e.To
			switch {
			case index[v] == -1: // tree edge
				visit(v)
				low[u] = min(low[u], low[v])
			case onStack[v]: // back edge (or cross edge) inside the current SCC candidate
				low[u] = min(low[u], index[v])
			}
			// otherwise v belongs to an SCC that is already complete: ignore
		}
		if low[u] == index[u] { // u is the root of an SCC
			var group []int
			for {
				x := stack[len(stack)-1]
				stack = stack[:len(stack)-1]
				onStack[x] = false
				group = append(group, x)
				if x == u {
					break
				}
			}
			components = append(components, group)
		}
	}
	for s := 0; s < n; s++ {
		if index[s] == -1 {
			visit(s)
		}
	}
	return groups.Normalise(components), nil
}
