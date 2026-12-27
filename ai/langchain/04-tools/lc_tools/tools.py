"""Defining tools: ``@tool``, typed arguments, artifacts, injected arguments and tool errors.

Author: Animesh Kumar Dubey

A tool is a function plus a JSON schema. The model only ever sees the schema (name,
description, argument types and descriptions), so those are prompt engineering: vague names
and missing descriptions produce wrong calls.
"""

from __future__ import annotations

import threading
from typing import Annotated, Literal

from langchain.tools import InjectedToolArg, ToolException, tool
from pydantic import BaseModel, Field, ValidationError

#: The "database" behind the tools: order id -> (owner, status, amount paid).
ORDERS: dict[int, tuple[str, str, float]] = {
    42: ("u1", "shipped", 120.0),
    43: ("u1", "processing", 980.0),
    77: ("u2", "delivered", 35.5),
}

#: Refunds above this need a human. The tool enforces it; the prompt only mentions it.
REFUND_LIMIT = 500.0

#: Dollars already paid back per order. Both rules are about the total: checked per call, two
#: refunds of 490 pass a limit of 500, and a third one pays back more than the customer paid.
REFUNDED: dict[int, float] = {}
_REFUND_LOCK = threading.Lock()  # tool calls of one turn run at the same time


def _owned_order(order_id: int, user_id: str) -> tuple[str, str, float]:
    order = ORDERS.get(order_id)
    # Same message for "missing" and "not yours": never confirm that someone else's order exists.
    if order is None or order[0] != user_id:
        raise ToolException(f"order {order_id} not found")
    return order


@tool(parse_docstring=True)
def order_status(order_id: int, user_id: Annotated[str, InjectedToolArg]) -> str:
    """Look up the shipping status of one of the customer's orders.

    Args:
        order_id: The numeric order id, for example 42.
        user_id: Injected by the application, never chosen by the model.
    """
    _, status, _ = _owned_order(order_id, user_id)
    return f"order {order_id} is {status}"


class RefundArgs(BaseModel):
    """Arguments of :func:`refund_order` as an explicit schema (constraints the model sees)."""

    order_id: int = Field(description="The order to refund.")
    amount: float = Field(gt=0, description="Amount to refund in dollars.")
    reason: Literal["damaged", "late", "duplicate_charge", "other"] = Field(description="Why the refund is due.")
    user_id: Annotated[str, InjectedToolArg] = Field(description="Injected by the application.")


@tool(args_schema=RefundArgs)
def refund_order(order_id: int, amount: float, reason: str, user_id: str) -> str:
    """Refund part or all of an order. Refunds above 500 dollars are escalated to a human."""
    _, _, paid = _owned_order(order_id, user_id)
    with _REFUND_LOCK:
        total = round(REFUNDED.get(order_id, 0.0) + amount, 2)
        if total > paid:
            raise ToolException(f"cannot refund {total:.2f}, order {order_id} only paid {paid:.2f}")
        if total > REFUND_LIMIT:
            raise ToolException(f"refund of {total:.2f} needs human approval (limit {REFUND_LIMIT:.0f})")
        REFUNDED[order_id] = total
    return f"refunded {amount:.2f} on order {order_id} ({reason})"


@tool(response_format="content_and_artifact")
def list_orders(user_id: Annotated[str, InjectedToolArg]) -> tuple[str, list[dict[str, object]]]:
    """List the customer's orders with their status."""
    rows = [
        {"order_id": oid, "status": status, "paid": paid}
        for oid, (owner, status, paid) in sorted(ORDERS.items())
        if owner == user_id
    ]
    # content goes back to the model (short); the artifact stays with the application (full rows).
    content = ", ".join(f"{r['order_id']}:{r['status']}" for r in rows) or "no orders"
    return content, rows


def explain_validation_error(error: ValidationError) -> str:
    """Tell the model *which* argument was wrong (``True`` would only say "validation error")."""
    problems = [f"{'.'.join(str(p) for p in e['loc'])}: {e['msg']}" for e in error.errors()]
    return "invalid arguments: " + "; ".join(problems)


for _tool in (order_status, refund_order, list_orders):
    # Turn ToolException into an error ToolMessage the model can read and react to.
    _tool.handle_tool_error = True
    # Bad arguments (wrong type, unknown enum) also go back to the model instead of crashing.
    _tool.handle_validation_error = explain_validation_error

TOOLS = [order_status, refund_order, list_orders]
