"""Key-movement report: how much data moves when one node is added?

Run ``python3 -m sharding.report`` (or ``make report``) to print the table.
The same rows are checked by the tests and stored in a golden file.

Theory, adding one node to N:

* ``hash % N`` keeps a key only if ``h % N == h % (N+1)``: about N/(N+1) move.
* A consistent-hash ring hands the new node about 1/(N+1) of the ring, so
  about 1/(N+1) of the keys move, and they all move *to* the new node.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from sharding.consistent_hash import ConsistentHashRing
from sharding.modulo import ModuloRouter
from sharding.rebalancing import movement_report


def key_movement_table(
    num_keys: int = 10_000,
    node_counts: tuple[int, ...] = (4, 8, 16),
    vnode_options: tuple[int, ...] = (1, 10, 100),
) -> list[dict[str, object]]:
    """One row per (strategy, N): percent of keys moved going from N to N+1 nodes.

    ``imbalance`` is the largest shard divided by the ideal share after the
    change (1.0 is perfectly even), which shows why virtual nodes matter.
    """
    keys = [f"user:{i}" for i in range(num_keys)]
    rows: list[dict[str, object]] = []
    for n in node_counts:
        names = [f"node{i}" for i in range(n)]
        ideal = num_keys / (n + 1)
        strategies: list[tuple[str, object, object]] = [
            ("hash mod N", ModuloRouter(names), ModuloRouter([*names, "new"]))
        ]
        for vnodes in vnode_options:
            ring = ConsistentHashRing(names, vnodes=vnodes)
            bigger = ring.copy()
            bigger.add_node("new")
            strategies.append((f"ring, {vnodes} vnodes", ring, bigger))
        for label, before, after in strategies:
            report = movement_report(keys, before, after)  # type: ignore[arg-type]
            rows.append(
                {
                    "strategy": label,
                    "nodes_before": n,
                    "nodes_after": n + 1,
                    "percent_moved": round(report.percent_moved, 2),
                    "ideal_percent": round(100 / (n + 1), 2),
                    "imbalance": round(max(report.after.values()) / ideal, 2),
                }
            )
    return rows


def format_table(rows: list[dict[str, object]]) -> str:
    """Render rows as a Markdown table (pastes straight into the README)."""
    header = "| strategy | N -> N+1 | keys moved | ideal (1/(N+1)) | max shard / ideal |"
    lines = [header, "|---|---|---|---|---|"]
    for r in rows:
        lines.append(
            f"| {r['strategy']} | {r['nodes_before']} -> {r['nodes_after']} | "
            f"{r['percent_moved']:.2f}% | {r['ideal_percent']:.2f}% | {r['imbalance']:.2f} |"
        )
    return "\n".join(lines)


if __name__ == "__main__":  # pragma: no cover - manual report
    print(format_table(key_movement_table()))
