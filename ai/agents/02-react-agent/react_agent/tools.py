"""Typed tools for the order-support agent.

Author: Animesh Kumar Dubey

The model only ever sees a tool's *schema*: name, description and JSON Schema
for the arguments. A Pydantic `args_schema` makes that schema precise (enums,
patterns, ranges, per-field descriptions) and makes LangGraph's `ToolNode`
reject bad arguments *before* the tool body runs, returning an error
`ToolMessage` the model can read and correct.
"""

from __future__ import annotations

from typing import Literal

from langchain_core.tools import tool
from pydantic import BaseModel, Field

ORDERS = {
    "A100": {"status": "delivered", "total": 42.5, "items": ["Dune"]},
    "A101": {"status": "shipped", "total": 10.0, "items": ["Emma"]},
}
STOCK = {"Dune": 3, "Emma": 0, "Ulysses": 7}


class OrderServiceDown(RuntimeError):
    """Raised by the fake backend for one magic id, to show execution errors."""


class LookupOrder(BaseModel):
    order_id: str = Field(pattern=r"^A\d{3}$", description="Order id, e.g. A100")


class CheckStock(BaseModel):
    title: str = Field(min_length=1, description="Exact book title")
    warehouse: Literal["north", "south"] = Field(default="north", description="Which warehouse to ask")


class RefundQuote(BaseModel):
    order_id: str = Field(pattern=r"^A\d{3}$")
    percent: int = Field(ge=1, le=100, description="Share of the order total to refund")


@tool(args_schema=LookupOrder)
def lookup_order(order_id: str) -> dict:
    """Fetch status, total and items for one order."""
    if order_id == "A999":
        raise OrderServiceDown("orders backend unavailable")
    if order_id not in ORDERS:
        return {"error": f"no order {order_id}"}  # a business miss is data, not an exception
    return {"order_id": order_id, **ORDERS[order_id]}


@tool(args_schema=CheckStock)
def check_stock(title: str, warehouse: str = "north") -> str:
    """How many copies of a title a warehouse holds."""
    return f"{title}: {STOCK.get(title, 0)} in {warehouse}"


@tool(args_schema=RefundQuote)
def refund_quote(order_id: str, percent: int) -> str | dict:
    """Quote (do not issue) a partial refund."""
    if order_id not in ORDERS:
        return {"error": f"no order {order_id}"}
    total = ORDERS[order_id]["total"]
    return f"{total * percent / 100:.2f}"


ALL_TOOLS = [lookup_order, check_stock, refund_quote]
