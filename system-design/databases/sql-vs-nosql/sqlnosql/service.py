"""The four models behind one API, with metrics: what ``make run`` serves.

:class:`ShopService` loads the same dataset into all four stores and runs any
access pattern on the model the caller picks. Every call records the
operation's cost (round trips, items read and written, modelled latency) in
the metrics registry, so ``GET /metrics`` compares the models on live traffic.

Writes go only to the model they name: the four stores are independent
databases, as they would be in production. ``model=all`` is accepted on the
read routes and runs the read on every model, to compare answers and costs.

Time: the service runs on :class:`ShopClock`, the wall clock shifted so that
"now" starts on day 90, the day after the dataset ends (orders placed over
HTTP then sort after the loaded ones and land in the reports' last month).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import threading

from sqlnosql.clock import Clock, SystemClock
from sqlnosql.cost import Cost, StoreError
from sqlnosql.domain import DAY_MS, DAYS, generate
from sqlnosql.metrics import Registry
from sqlnosql.models import MODELS, build


class ShopClock:
    """Wall-clock time, moved so the service starts at the end of the dataset."""

    def __init__(self, base: Clock | None = None, start_ms: int = DAYS * DAY_MS) -> None:
        """Remember where the wall clock was when the service started."""
        self.base = base or SystemClock()
        self.offset = start_ms - self.base.now_ms()

    def now_ms(self) -> float:
        """Shop time in milliseconds (day 90 at start)."""
        return self.base.now_ms() + self.offset


class ShopService:
    """Four loaded stores, id generators and metrics."""

    def __init__(self, clock: Clock | None = None, registry: Registry | None = None) -> None:
        """Load the dataset into every model."""
        self.clock = clock or ShopClock()
        ds = generate()
        self.stores = {}
        for m in MODELS:
            store = build(m, clock=self.clock)
            store.load(ds)
            self.stores[m] = store
        self.users = {u.user_id for u in ds.users}
        self.products = {p.product_id for p in ds.products}
        self._ids = {m: (itertools.count(1), itertools.count(1)) for m in MODELS}
        self._id_lock = threading.Lock()
        r = self.registry = registry or Registry()
        self.m_requests = r.counter("http_requests_total", "HTTP requests by method, route, status and model",
                                    ("method", "route", "status", "model"))
        self.m_http_latency = r.histogram("http_request_duration_seconds", "Server time per HTTP request")
        self.m_ops = r.counter("db_operations_total", "Store operations by model, access pattern and outcome",
                               ("model", "op", "outcome"))
        self.m_reads = r.counter("db_items_read_total", "Rows, documents, items, nodes and edges read", ("model",))
        self.m_writes = r.counter("db_items_written_total", "Rows, documents, items, nodes and edges written", ("model",))
        self.m_trips = r.counter("db_round_trips_total", "Requests sent to the database", ("model",))
        self.m_scatter = r.counter("db_scatter_operations_total", "Operations without a partition key", ("model",))
        self.m_txn = r.counter("db_two_phase_writes_total",
                               "Operations whose writes used a multi-item transaction protocol (2x write cost)",
                               ("model",))
        self.m_model_latency = {m: r.histogram(f"db_{m}_model_latency_seconds",
                                               f"Modelled latency of {m} operations (cost model, one idle node)")
                                for m in MODELS}
        self.g_rows = r.gauge("shop_orders", "Orders held by each model", ("model",))
        self.g_gsi = r.gauge("wide_gsi_pending_updates", "Base-table writes not yet applied to GSI1")
        self.g_doc = r.gauge("document_largest_bytes", "Size of the largest stored document")

    def new_order_id(self, model: str) -> str:
        """Next order id for ``model`` (``w000001`` ...)."""
        with self._id_lock:
            return f"w{next(self._ids[model][0]):06d}"

    def new_review_id(self, model: str) -> str:
        """Next review id for ``model``."""
        with self._id_lock:
            return f"rw{next(self._ids[model][1]):06d}"

    def call(self, model: str, op: str, *args) -> tuple[object, Cost]:
        """Run one access pattern on one model and record its cost; store errors are re-raised."""
        if model not in self.stores:
            raise ValueError(f"unknown model {model!r}")
        try:
            result, cost = getattr(self.stores[model], op)(*args)
        except StoreError as exc:
            self.m_ops.inc(model=model, op=op, outcome=exc.code)
            raise
        outcome = "duplicate" if isinstance(result, dict) and result.get("duplicate") else "ok"
        self.m_ops.inc(model=model, op=op, outcome=outcome)
        self.m_reads.inc(cost.reads, model=model)
        self.m_writes.inc(cost.writes, model=model)
        self.m_trips.inc(cost.round_trips, model=model)
        if cost.scatter:
            self.m_scatter.inc(model=model)
        if cost.txn:
            self.m_txn.inc(model=model)
        self.m_model_latency[model].observe(cost.latency_ms() / 1_000.0)
        return result, cost

    def compare(self, op: str, *args) -> dict:
        """Run a read on every model: each one's cost, and whether all answers were equal."""
        answers, costs = {}, {}
        for m in MODELS:
            answers[m], c = self.call(m, op, *args)
            costs[m] = c.view()
        same = len({json.dumps(a, sort_keys=True) for a in answers.values()}) == 1
        return {"same_answer": same, "result": answers["sql"], "costs": costs,
                "answers": None if same else answers}

    def refresh_metrics(self) -> None:
        """Set the gauges that are read from the stores."""
        sql, doc, wide, graph = (self.stores[m] for m in MODELS)
        self.g_rows.set(sql.counts()["orders"], model="sql")
        self.g_rows.set(doc.counts()["orders"], model="document")
        self.g_rows.set(graph.counts()["nodes_order"], model="graph")
        with wide.lock:
            self.g_rows.set(sum(1 for k in wide.table.items if k[1].startswith("ORDER#")), model="wide")
            wide.gsi.pump()
            self.g_gsi.set(len(wide.gsi.pending))
        self.g_doc.set(doc.largest_document()[1])
