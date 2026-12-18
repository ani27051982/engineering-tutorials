"""The schema the lesson extracts: a triaged support ticket.

Author: Animesh Kumar Dubey

The docstring and field descriptions are not decoration: ``with_structured_output`` turns them
into the tool/JSON schema the model reads. Constraints (``Literal``, ``ge``/``le``, validators)
run on the model's output, so a model that "almost" follows the schema fails loudly here
instead of corrupting data downstream.
"""

from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, Field, field_validator


class TicketTriage(BaseModel):
    """Triage of one customer support ticket."""

    category: Literal["billing", "bug", "other"] = Field(description="Which team should handle the ticket.")
    priority: int = Field(ge=1, le=5, description="1 is most urgent, 5 least urgent.")
    summary: str = Field(description="At most twelve words.")
    order_id: int | None = Field(default=None, description="Order number if the ticket mentions one.")

    @field_validator("summary")
    @classmethod
    def summary_is_short(cls, value: str) -> str:
        if len(value.split()) > 12:
            raise ValueError("summary must be at most twelve words")
        return value.strip()
