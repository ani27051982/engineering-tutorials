"""The four data models of the same shop, behind one interface.

Author: Animesh Kumar Dubey
"""

from sqlnosql.models.document import DocumentStore
from sqlnosql.models.graph import GraphStore
from sqlnosql.models.sql import SqlStore
from sqlnosql.models.wide import WideStore

MODELS = ("sql", "document", "wide", "graph")

__all__ = ["MODELS", "DocumentStore", "GraphStore", "SqlStore", "WideStore", "build"]


def build(model: str, clock=None, **kw):
    """A new, empty store of the given model (``wide`` takes the clock for its GSI lag)."""
    if model == "sql":
        return SqlStore(**kw)
    if model == "document":
        return DocumentStore(**kw)
    if model == "wide":
        return WideStore(clock=clock, **kw)
    if model == "graph":
        return GraphStore(**kw)
    raise ValueError(f"unknown model {model!r}; use one of {', '.join(MODELS)}")
