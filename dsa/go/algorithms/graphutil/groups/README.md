# graphutil/groups (support code, not a lesson)

Package `tutorials/dsa/algorithms/graphutil/groups`.

`Normalise(groups [][]int) [][]int` puts a partition of the vertices into the
canonical form used by every lesson that returns groups (connected
components, Kosaraju and Tarjan SCCs) and by the shared fixtures:

* each group sorted ascending;
* groups sorted by their first (smallest) element;
* never nil (`[]` for an empty graph).

Traversal order then no longer matters, so different algorithms (and
languages) can be compared with plain equality.
