/**
 * Normalisers that make graph results comparable across implementations and
 * languages. Support code, not a lesson.
 *
 * @module algorithms/graphutil/groups
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Canonical form of a partition of vertices (connected components, strongly
 * connected components): every group sorted ascending, then the groups sorted
 * by their first (= smallest) element. The result no longer depends on the
 * order in which a DFS or BFS happened to discover the groups.
 * Time O(V log V), space O(V). The input is not mutated.
 * @param {ReadonlyArray<ReadonlyArray<number>>} groups disjoint, non-empty groups
 * @returns {number[][]} new normalised list
 */
export function normaliseGroups(groups) {
  return groups
    .map((group) => [...group].sort((a, b) => a - b))
    .sort((a, b) => a[0] - b[0]);
}

/**
 * Canonical form of an undirected weighted edge list (used to compare spanning
 * trees): each edge becomes `[min(u, v), max(u, v), w]`, and the list is sorted
 * lexicographically. Two MSTs with the same edge SET normalise identically.
 * Time O(E log E), space O(E). The input is not mutated.
 * @param {ReadonlyArray<readonly number[]>} edges `[u, v, w]`
 * @returns {number[][]}
 */
export function normaliseEdges(edges) {
  return edges
    .map(([u, v, w]) => [Math.min(u, v), Math.max(u, v), w])
    .sort((a, b) => a[0] - b[0] || a[1] - b[1] || a[2] - b[2]);
}
