// Package kruskal implements Kruskal's minimum spanning forest algorithm
// with a union-find (disjoint set) structure.
//
// Author: Animesh Kumar Dubey
package kruskal

import (
	"cmp"
	"slices"

	"tutorials/dsa/algorithms/graphutil"
)

// Kruskal returns a minimum spanning FOREST of the undirected graph with
// vertices 0..n-1: for each connected component, a set of edges that connects
// it with the smallest possible total weight. A disconnected graph is not an
// error; the result has n - (number of components) edges.
//
// Edges are [u, v] (weight 1) or [u, v, w]; negative weights are allowed,
// self-loops are never chosen and parallel edges are fine.
//
// Steps: sort the edges by weight with a STABLE sort (ties keep input order,
// which makes the answer deterministic), then take each edge in that order
// and accept it if and only if its endpoints are in different trees so far
// (union-find), merging the two trees. Each accepted edge is returned as
// given in the input, [u, v, w] with its orientation unchanged and w filled
// in, in acceptance order.
//
// Why greedy works (cut property): the cheapest edge leaving any set of
// vertices belongs to some minimum spanning tree. When Kruskal accepts an
// edge, it is the cheapest edge between its endpoint's tree and the rest of
// the graph, because every cheaper edge was looked at earlier.
//
// Errors: the shared validation from graphutil.
//
// Complexity: O(E log E) time for the sort, plus nearly O(E) for union-find
// (O(E α(V)), α = inverse Ackermann); O(V + E) space.
func Kruskal(n int, edges [][]int) ([][]int, error) {
	if _, err := graphutil.BuildAdjacency(n, edges, false); err != nil {
		return nil, err // validates n and every edge
	}
	weighted := make([][]int, len(edges))
	for i, e := range edges {
		w := graphutil.DefaultWeight
		if len(e) == 3 {
			w = e[2]
		}
		weighted[i] = []int{e[0], e[1], w}
	}
	slices.SortStableFunc(weighted, func(a, b []int) int { return cmp.Compare(a[2], b[2]) })

	ds := newDisjointSet(n)
	tree := make([][]int, 0, max(n-1, 0))
	for _, e := range weighted {
		if ds.union(e[0], e[1]) { // false for a self-loop or an edge inside one tree
			tree = append(tree, e)
		}
	}
	return tree, nil
}

// disjointSet is a union-find structure over 0..n-1: a forest where each
// tree is one set and its root names the set.
type disjointSet struct {
	parent, rank []int
}

func newDisjointSet(n int) *disjointSet {
	ds := &disjointSet{parent: make([]int, n), rank: make([]int, n)}
	for i := range ds.parent {
		ds.parent[i] = i // every vertex starts as its own set
	}
	return ds
}

// find returns the root of x's set, halving the path on the way (every
// visited node is pointed at its grandparent), which keeps trees flat.
func (ds *disjointSet) find(x int) int {
	for ds.parent[x] != x {
		ds.parent[x] = ds.parent[ds.parent[x]]
		x = ds.parent[x]
	}
	return x
}

// union merges the sets of a and b and reports whether they were different.
// Union by rank hangs the shorter tree under the taller one, so trees stay
// O(log n) high even before path compression.
func (ds *disjointSet) union(a, b int) bool {
	ra, rb := ds.find(a), ds.find(b)
	if ra == rb {
		return false
	}
	if ds.rank[ra] < ds.rank[rb] {
		ra, rb = rb, ra
	}
	ds.parent[rb] = ra
	if ds.rank[ra] == ds.rank[rb] {
		ds.rank[ra]++
	}
	return true
}
