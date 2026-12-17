// Package prim implements Prim's minimum spanning forest algorithm (the lazy
// version with a binary heap).
//
// Author: Animesh Kumar Dubey
package prim

import (
	"container/heap"

	"tutorials/dsa/algorithms/graphutil"
)

// Prim returns a minimum spanning FOREST of the undirected graph with
// vertices 0..n-1, as edges [u, v, w] where u was already in the tree when
// the edge was added. Edges are [u, v] (weight 1) or [u, v, w]; negative
// weights are allowed, self-loops are never chosen and parallel edges are
// fine.
//
// It grows one tree at a time. Start with vertex 0 alone in the tree and all
// its edges in a min-heap. Repeatedly pop the cheapest edge; if its far end
// is already in the tree the entry is stale (that vertex joined through a
// cheaper edge after this one was pushed) and is skipped; otherwise add the
// vertex and edge, and push the new vertex's edges to outside vertices. When
// the heap runs dry the component is spanned: restart from the smallest
// vertex not in the forest yet. This "lazy" version keeps stale entries in
// the heap instead of decreasing keys, which container/heap does not do
// directly.
//
// Each step adds the cheapest edge leaving the current tree, which belongs to
// some minimum spanning tree (cut property). When several MSTs exist, the one
// returned depends on heap tie-breaks; its total weight does not.
//
// Errors: the shared validation from graphutil.
//
// Complexity: O(E log E) time (every edge end is pushed at most once per
// direction), O(V + E) space.
func Prim(n int, edges [][]int) ([][]int, error) {
	adj, err := graphutil.BuildAdjacency(n, edges, false)
	if err != nil {
		return nil, err
	}
	inTree := make([]bool, n)
	tree := make([][]int, 0, max(n-1, 0))
	pq := &edgeHeap{}
	seq := 0
	// grow adds v to the tree and offers its edges to vertices outside it.
	grow := func(v int) {
		inTree[v] = true
		for _, e := range adj[v] {
			if !inTree[e.To] { // skips self-loops and edges back into the tree
				seq++
				heap.Push(pq, candidate{w: e.Weight, seq: seq, from: v, to: e.To})
			}
		}
	}
	for root := 0; root < n; root++ {
		if inTree[root] {
			continue
		}
		grow(root)
		for pq.Len() > 0 {
			c := heap.Pop(pq).(candidate)
			if inTree[c.to] {
				continue // stale: c.to joined through a cheaper edge
			}
			tree = append(tree, []int{c.from, c.to, c.w})
			grow(c.to)
		}
	}
	return tree, nil
}

// candidate is an edge from a tree vertex to a vertex that was outside the
// tree when it was pushed.
type candidate struct {
	w, seq   int // priority: weight, then push order
	from, to int
}

// edgeHeap is a binary min-heap of candidates for container/heap.
type edgeHeap []candidate

func (h edgeHeap) Len() int { return len(h) }
func (h edgeHeap) Less(i, j int) bool {
	if h[i].w != h[j].w {
		return h[i].w < h[j].w
	}
	return h[i].seq < h[j].seq
}
func (h edgeHeap) Swap(i, j int) { h[i], h[j] = h[j], h[i] }
func (h *edgeHeap) Push(x any)   { *h = append(*h, x.(candidate)) }
func (h *edgeHeap) Pop() any {
	old := *h
	last := old[len(old)-1]
	*h = old[:len(old)-1]
	return last
}
