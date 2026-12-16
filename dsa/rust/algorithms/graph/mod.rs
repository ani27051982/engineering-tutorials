//! # Graphs: BFS, DFS, Dijkstra and topological sort
//!
//! A graph with `n` vertices numbered `0..n`, stored as **adjacency lists**:
//! `adjacency[u]` lists `(v, weight)` for every edge leaving `u`, in the
//! order the edges were added. That order matters: it decides which
//! neighbour BFS and DFS visit first, and the shared fixtures depend on it.
//! An undirected edge is stored in both lists when it is added.
//!
//! | Algorithm | Time | Space | Answers |
//! |---|---|---|---|
//! | [`Graph::bfs`] | O(V + E) | O(V) | visit order by distance in edges |
//! | [`Graph::dfs`] | O(V + E) | O(V) | visit order going deep first |
//! | [`Graph::dijkstra`] | O((V + E) log V) | O(V + E) | shortest weighted distances |
//! | [`Graph::topological_sort`] | O(V + E) | O(V) | an order that respects every edge |
//!
//! BFS and Kahn's algorithm both run on the tutorial
//! [`Queue`], so this lesson also
//! exercises the circular buffer from `datastructures/queue`.

use crate::datastructures::queue::Queue;
use crate::DsaError;
use std::cmp::Reverse;
use std::collections::BinaryHeap;

/// A directed or undirected graph with non-negative integer edge weights.
///
/// ```
/// use dsa::algorithms::graph::Graph;
///
/// let mut g = Graph::new(4, false);
/// g.add_edge(0, 1)?;
/// g.add_edge(0, 2)?;
/// g.add_weighted_edge(1, 3, 5)?;
/// assert_eq!(g.bfs(0)?, vec![0, 1, 2, 3]);
/// assert_eq!(g.dijkstra(0)?, vec![Some(0), Some(1), Some(1), Some(6)]);
/// # Ok::<(), dsa::DsaError>(())
/// ```
#[derive(Debug, Clone)]
pub struct Graph {
    adjacency: Vec<Vec<(usize, u64)>>,
    directed: bool,
}

impl Graph {
    /// Creates a graph with `vertex_count` vertices and no edges. O(V).
    pub fn new(vertex_count: usize, directed: bool) -> Self {
        Self {
            adjacency: vec![Vec::new(); vertex_count],
            directed,
        }
    }

    /// Number of vertices. O(1).
    pub fn vertex_count(&self) -> usize {
        self.adjacency.len()
    }

    /// `true` if edges have a direction. O(1).
    pub fn is_directed(&self) -> bool {
        self.directed
    }

    /// Adds an edge of weight 1 from `u` to `v` (and `v` to `u` when the
    /// graph is undirected). O(1) amortised.
    ///
    /// # Errors
    /// [`DsaError::VertexOutOfRange`] if either endpoint does not exist.
    pub fn add_edge(&mut self, u: usize, v: usize) -> Result<(), DsaError> {
        self.add_weighted_edge(u, v, 1)
    }

    /// Adds an edge with the given `weight`. O(1) amortised.
    ///
    /// # Errors
    /// [`DsaError::VertexOutOfRange`] if either endpoint does not exist.
    pub fn add_weighted_edge(&mut self, u: usize, v: usize, weight: u64) -> Result<(), DsaError> {
        self.check_vertex(u)?;
        self.check_vertex(v)?;
        self.adjacency[u].push((v, weight));
        if !self.directed {
            self.adjacency[v].push((u, weight));
        }
        Ok(())
    }

    /// Neighbours of `u` with edge weights, in insertion order.
    ///
    /// # Errors
    /// [`DsaError::VertexOutOfRange`] if `u` does not exist.
    pub fn neighbours(&self, u: usize) -> Result<&[(usize, u64)], DsaError> {
        self.check_vertex(u)?;
        Ok(&self.adjacency[u])
    }

    /// Breadth-first search from `source`: vertices in the order they are
    /// dequeued, which is non-decreasing distance in edges. Only vertices
    /// reachable from `source` appear. O(V + E).
    ///
    /// Vertices are marked as seen when they are **enqueued**, not when they
    /// are dequeued; marking late lets a vertex enter the queue twice.
    ///
    /// # Errors
    /// [`DsaError::VertexOutOfRange`] if `source` does not exist.
    pub fn bfs(&self, source: usize) -> Result<Vec<usize>, DsaError> {
        self.check_vertex(source)?;
        let mut seen = vec![false; self.vertex_count()];
        let mut order = Vec::new();
        let mut queue = Queue::new();
        seen[source] = true;
        queue.enqueue(source);
        while let Ok(u) = queue.dequeue() {
            order.push(u);
            for &(v, _) in &self.adjacency[u] {
                if !seen[v] {
                    seen[v] = true;
                    queue.enqueue(v);
                }
            }
        }
        Ok(order)
    }

    /// Depth-first search from `source`: recursive pre-order, trying
    /// neighbours in adjacency order. Only reachable vertices appear. O(V + E).
    ///
    /// The recursion is as deep as the longest DFS path (up to V), which is
    /// fine for teaching-sized graphs; an explicit stack avoids that limit.
    ///
    /// # Errors
    /// [`DsaError::VertexOutOfRange`] if `source` does not exist.
    pub fn dfs(&self, source: usize) -> Result<Vec<usize>, DsaError> {
        self.check_vertex(source)?;
        let mut seen = vec![false; self.vertex_count()];
        let mut order = Vec::new();
        self.visit(source, &mut seen, &mut order);
        Ok(order)
    }

    fn visit(&self, u: usize, seen: &mut [bool], order: &mut Vec<usize>) {
        seen[u] = true;
        order.push(u);
        for &(v, _) in &self.adjacency[u] {
            if !seen[v] {
                self.visit(v, seen, order);
            }
        }
    }

    /// Dijkstra's shortest paths from `source`. `result[v]` is the smallest
    /// total weight of a path `source -> v`, or `None` if `v` is unreachable
    /// (the fixtures write that as `-1`). O((V + E) log V) with a binary heap.
    ///
    /// Correct only because weights are non-negative (`u64`): once a vertex
    /// is popped with the smallest tentative distance, no later path can be
    /// shorter.
    ///
    /// # Errors
    /// [`DsaError::VertexOutOfRange`] if `source` does not exist.
    pub fn dijkstra(&self, source: usize) -> Result<Vec<Option<u64>>, DsaError> {
        self.check_vertex(source)?;
        let mut distance: Vec<Option<u64>> = vec![None; self.vertex_count()];
        // BinaryHeap is a max-heap; Reverse turns it into a min-heap.
        let mut heap = BinaryHeap::new();
        distance[source] = Some(0);
        heap.push(Reverse((0u64, source)));
        while let Some(Reverse((dist_u, u))) = heap.pop() {
            // "Lazy deletion": skip stale entries instead of decreasing keys.
            if distance[u].is_some_and(|best| dist_u > best) {
                continue;
            }
            for &(v, weight) in &self.adjacency[u] {
                let candidate = dist_u.saturating_add(weight);
                if distance[v].is_none_or(|best| candidate < best) {
                    distance[v] = Some(candidate);
                    heap.push(Reverse((candidate, v)));
                }
            }
        }
        Ok(distance)
    }

    /// Kahn's algorithm: repeatedly output a vertex with no remaining
    /// incoming edges. The FIFO queue is seeded with every zero in-degree
    /// vertex in ascending id order, which makes the result deterministic.
    ///
    /// Returns an empty `Vec` if the graph has a cycle (some vertex never
    /// reaches in-degree 0). For an undirected graph every edge counts both
    /// ways, so any edge forms a cycle. O(V + E).
    pub fn topological_sort(&self) -> Vec<usize> {
        let n = self.vertex_count();
        let mut in_degree = vec![0usize; n];
        for edges in &self.adjacency {
            for &(v, _) in edges {
                in_degree[v] += 1;
            }
        }
        let mut queue = Queue::new();
        for (vertex, _) in in_degree.iter().enumerate().filter(|(_, &d)| d == 0) {
            queue.enqueue(vertex);
        }
        let mut order = Vec::with_capacity(n);
        while let Ok(u) = queue.dequeue() {
            order.push(u);
            for &(v, _) in &self.adjacency[u] {
                in_degree[v] -= 1;
                if in_degree[v] == 0 {
                    queue.enqueue(v);
                }
            }
        }
        if order.len() == n {
            order
        } else {
            Vec::new()
        }
    }

    fn check_vertex(&self, vertex: usize) -> Result<(), DsaError> {
        if vertex < self.vertex_count() {
            Ok(())
        } else {
            Err(DsaError::VertexOutOfRange {
                vertex,
                vertex_count: self.vertex_count(),
            })
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tree() -> Graph {
        let mut g = Graph::new(6, false);
        for (u, v) in [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)] {
            g.add_edge(u, v).unwrap();
        }
        g
    }

    #[test]
    fn bfs_visits_level_by_level() {
        assert_eq!(tree().bfs(0), Ok(vec![0, 1, 2, 3, 4, 5]));
    }

    #[test]
    fn dfs_goes_deep_first() {
        assert_eq!(tree().dfs(0), Ok(vec![0, 1, 3, 4, 2, 5]));
    }

    #[test]
    fn undirected_edges_appear_in_both_lists() {
        let g = tree();
        assert_eq!(g.neighbours(1).unwrap(), &[(0, 1), (3, 1), (4, 1)]);
        assert!(!g.is_directed());
    }

    #[test]
    fn directed_traversal_skips_unreachable_vertices() {
        let mut g = Graph::new(4, true);
        g.add_edge(1, 0).unwrap();
        g.add_edge(0, 2).unwrap();
        assert_eq!(g.bfs(0), Ok(vec![0, 2]));
        assert_eq!(g.dfs(0), Ok(vec![0, 2]));
    }

    #[test]
    fn invalid_vertices_are_errors() {
        let mut g = Graph::new(2, true);
        assert_eq!(
            g.add_edge(0, 5),
            Err(DsaError::VertexOutOfRange {
                vertex: 5,
                vertex_count: 2
            })
        );
        assert!(g.bfs(2).is_err());
        assert!(g.dfs(9).is_err());
        assert!(g.dijkstra(3).is_err());
    }

    #[test]
    fn dijkstra_prefers_cheaper_longer_paths() {
        let mut g = Graph::new(5, true);
        for (u, v, w) in [
            (0, 1, 4),
            (0, 2, 1),
            (2, 1, 2),
            (1, 3, 1),
            (2, 3, 5),
            (3, 4, 3),
        ] {
            g.add_weighted_edge(u, v, w).unwrap();
        }
        assert_eq!(
            g.dijkstra(0),
            Ok(vec![Some(0), Some(3), Some(1), Some(4), Some(7)])
        );
    }

    #[test]
    fn dijkstra_reports_unreachable_as_none() {
        let mut g = Graph::new(3, false);
        g.add_weighted_edge(0, 1, 7).unwrap();
        assert_eq!(g.dijkstra(0), Ok(vec![Some(0), Some(7), None]));
    }

    #[test]
    fn topological_sort_respects_every_edge() {
        let mut g = Graph::new(6, true);
        let edges = [(5, 2), (5, 0), (4, 0), (4, 1), (2, 3), (3, 1)];
        for (u, v) in edges {
            g.add_edge(u, v).unwrap();
        }
        let order = g.topological_sort();
        assert_eq!(order, vec![4, 5, 2, 0, 3, 1]);
        let position = |x: usize| order.iter().position(|&y| y == x).unwrap();
        for (u, v) in edges {
            assert!(position(u) < position(v));
        }
    }

    #[test]
    fn topological_sort_of_a_cycle_is_empty() {
        let mut g = Graph::new(3, true);
        for (u, v) in [(0, 1), (1, 2), (2, 0)] {
            g.add_edge(u, v).unwrap();
        }
        assert!(g.topological_sort().is_empty());
        assert_eq!(Graph::new(3, true).topological_sort(), vec![0, 1, 2]);
    }
}
