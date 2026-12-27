"""Asserting on traces: record the run tree through callbacks and compare its shape.

Author: Animesh Kumar Dubey

Output-only assertions miss regressions such as "the retriever is now called twice" or "the
reranker silently fell out of the chain". Every runnable reports start/end events with a
``run_id`` and its ``parent_run_id``; a small handler rebuilds the tree, and the test pins it.
This is what LangSmith shows, without needing LangSmith in a unit test.
"""

from __future__ import annotations

import threading
from dataclasses import dataclass, field
from typing import Any
from uuid import UUID

from langchain_core.callbacks import BaseCallbackHandler


@dataclass
class Run:
    name: str
    kind: str
    parent: UUID | None
    children: list[UUID] = field(default_factory=list)
    error: str | None = None


class RunTreeRecorder(BaseCallbackHandler):
    """Builds the run tree. Thread-safe, because ``RunnableParallel`` branches run in threads."""

    def __init__(self) -> None:
        self.runs: dict[UUID, Run] = {}
        self.roots: list[UUID] = []
        self._lock = threading.Lock()

    def _start(self, kind: str, serialized: dict[str, Any] | None, run_id: UUID, parent_run_id: UUID | None, kwargs: dict[str, Any]) -> None:
        name = kwargs.get("name") or (serialized or {}).get("name") or kind
        with self._lock:
            self.runs[run_id] = Run(name=name, kind=kind, parent=parent_run_id)
            if parent_run_id in self.runs:
                self.runs[parent_run_id].children.append(run_id)
            else:
                self.roots.append(run_id)

    def on_chain_start(self, serialized: dict[str, Any], inputs: Any, *, run_id: UUID, parent_run_id: UUID | None = None, **kwargs: Any) -> None:
        self._start("chain", serialized, run_id, parent_run_id, kwargs)

    def on_chat_model_start(self, serialized: dict[str, Any], messages: Any, *, run_id: UUID, parent_run_id: UUID | None = None, **kwargs: Any) -> None:
        self._start("llm", serialized, run_id, parent_run_id, kwargs)

    def on_retriever_start(self, serialized: dict[str, Any], query: str, *, run_id: UUID, parent_run_id: UUID | None = None, **kwargs: Any) -> None:
        self._start("retriever", serialized, run_id, parent_run_id, kwargs)

    def on_tool_start(self, serialized: dict[str, Any], input_str: str, *, run_id: UUID, parent_run_id: UUID | None = None, **kwargs: Any) -> None:
        self._start("tool", serialized, run_id, parent_run_id, kwargs)

    def _error(self, error: BaseException, run_id: UUID) -> None:
        with self._lock:
            if run_id in self.runs:
                self.runs[run_id].error = type(error).__name__

    def on_chain_error(self, error: BaseException, *, run_id: UUID, **kwargs: Any) -> None:
        self._error(error, run_id)

    def on_llm_error(self, error: BaseException, *, run_id: UUID, **kwargs: Any) -> None:
        self._error(error, run_id)

    def on_retriever_error(self, error: BaseException, *, run_id: UUID, **kwargs: Any) -> None:
        self._error(error, run_id)

    def on_tool_error(self, error: BaseException, *, run_id: UUID, **kwargs: Any) -> None:
        self._error(error, run_id)

    def tree(self) -> list[str]:
        """Indented ``kind:name`` lines.

        Children of a sequence keep their start order (it is the execution order). Children of
        a ``RunnableParallel`` run in a thread pool and may start in any order, so they are sorted:
        without that, the snapshot would be flaky.
        """
        lines: list[str] = []

        def walk(run_id: UUID, depth: int) -> None:
            run = self.runs[run_id]
            suffix = f" !{run.error}" if run.error else ""
            lines.append(f"{'  ' * depth}{run.kind}:{run.name}{suffix}")
            children = run.children
            if run.name.startswith("RunnableParallel"):
                children = sorted(children, key=lambda c: (self.runs[c].kind, self.runs[c].name))
            for child in children:
                walk(child, depth + 1)

        for root in self.roots:
            walk(root, 0)
        return lines

    def count(self, kind: str, name: str | None = None) -> int:
        return sum(1 for r in self.runs.values() if r.kind == kind and (name is None or r.name == name))
