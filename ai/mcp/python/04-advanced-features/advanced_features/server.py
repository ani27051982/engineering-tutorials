"""Lesson 04: sampling, elicitation, progress, cancellation and logging on the library server.

Author: Animesh Kumar Dubey

Extends lesson 01's server with four tools:

  write_blurb(book_id)     sampling: the server borrows the CLIENT's model (Resolve + Sample)
  join_waitlist(book_id)   elicitation: asks the user a question mid-call (Resolve + Elicit)
  rebuild_index()          progress notifications plus protocol log messages
  export_catalogue(...)    a slow tool that cleans up correctly when the client cancels

Sampling and elicitation use resolvers (`Annotated[T, Resolve(fn)]`) rather than
`ctx.session.create_message()` / `ctx.elicit()`. The resolver form works on both protocol
eras: on 2026-07-28 the SDK *returns* the question in an InputRequiredResult and the client
retries the call with the answer; on 2025-11-25 and earlier it sends a server-to-client
request mid-call. The `ctx.*` forms only work on the older, push-style connection.
"""

# No `from __future__ import annotations` here: the tools below reference local resolver
# functions inside Annotated[...], and string annotations cannot see a closure's locals
# (the SDK raises InvalidSignature at registration).
import logging
import warnings
from dataclasses import dataclass, field
from typing import Annotated, Literal

import anyio
from mcp.server.mcpserver import (
    AcceptedElicitation,
    CancelledElicitation,
    Context,
    DeclinedElicitation,
    Elicit,
    ElicitationResult,
    MCPServer,
    Resolve,
    Sample,
)
from mcp.server.mcpserver.exceptions import ToolError
from mcp.shared.exceptions import MCPDeprecationWarning
from mcp.types import CreateMessageResult, SamplingMessage, TextContent
from pydantic import BaseModel, Field

from first_server.catalogue import Catalogue
from first_server.server import build_server

log = logging.getLogger(__name__)


@dataclass
class OpsState:
    """Server-side bookkeeping that tests (and an operator) can inspect."""

    waitlist: dict[str, list[str]] = field(default_factory=dict)
    exports_started: int = 0
    exports_finished: int = 0
    exports_cleaned_up: int = 0
    open_export_handles: set[int] = field(default_factory=set)


class Blurb(BaseModel):
    book_id: str
    blurb: str
    model: str = Field(description="Which model the CLIENT used; the server never chose it.")


class WaitlistForm(BaseModel):
    """Elicitation schemas must be flat: str, int, float, bool or a Literal of strings."""

    confirm: bool = Field(description="Join the waiting list for this book?")
    contact: Literal["email", "sms"] = Field(default="email", description="How should we tell you?")


class WaitlistResult(BaseModel):
    book_id: str
    status: Literal["joined", "declined", "cancelled", "not joined"]
    position: int | None = None


class IndexReport(BaseModel):
    indexed: int


class ExportReport(BaseModel):
    exported: int


def build_advanced_server(
    catalogue: Catalogue | None = None, state: OpsState | None = None
) -> tuple[MCPServer, OpsState]:
    """Lesson 01's server plus the four tools above. Returns the server and its OpsState."""
    cat = catalogue if catalogue is not None else Catalogue.seeded()
    ops = state if state is not None else OpsState()
    mcp = build_server(cat)

    # ---- sampling -------------------------------------------------------------------
    def draft_blurb(book_id: str) -> Sample:
        """Resolver: runs before the tool body; returning Sample asks the client's model.

        The request must render identically on every retry round (2026-07-28 matches the
        recorded answer to the exact question), so build it only from the arguments and
        stable data: no timestamps, no random ids.
        """
        book = cat.get(book_id)
        if book is None:
            raise ToolError(f"No book with id {book_id!r}")
        prompt = f"Write a one-sentence blurb for '{book.title}' by {book.author} ({book.year})."
        return Sample(
            [SamplingMessage(role="user", content=TextContent(type="text", text=prompt))],
            system_prompt="You write short, spoiler-free library blurbs.",
            max_tokens=80,
            temperature=0.0,
        )

    @mcp.tool()
    async def write_blurb(
        book_id: str, draft: Annotated[CreateMessageResult, Resolve(draft_blurb)]
    ) -> Blurb:
        """Write a catalogue blurb for a book using the connected client's language model."""
        text = draft.content.text if draft.content.type == "text" else ""
        return Blurb(book_id=book_id, blurb=text.strip(), model=draft.model)

    # ---- elicitation ----------------------------------------------------------------
    def ask_waitlist(book_id: str) -> Elicit[WaitlistForm]:
        """Resolver: only asks when the answer matters (the book is not available)."""
        book = cat.get(book_id)
        if book is None:
            raise ToolError(f"No book with id {book_id!r}")
        if book.available:
            raise ToolError(f"'{book.title}' is available; call reserve_book instead.")
        return Elicit(f"'{book.title}' is out. Join the waiting list?", WaitlistForm)

    @mcp.tool()
    async def join_waitlist(
        book_id: str, answer: Annotated[ElicitationResult[WaitlistForm], Resolve(ask_waitlist)]
    ) -> WaitlistResult:
        """Join the waiting list for an unavailable book (asks the user to confirm)."""
        match answer:
            case AcceptedElicitation(data=WaitlistForm(confirm=True, contact=contact)):
                queue = ops.waitlist.setdefault(book_id, [])
                queue.append(contact)
                return WaitlistResult(book_id=book_id, status="joined", position=len(queue))
            case AcceptedElicitation():
                return WaitlistResult(book_id=book_id, status="not joined")
            case DeclinedElicitation():
                return WaitlistResult(book_id=book_id, status="declined")
            case CancelledElicitation():
                return WaitlistResult(book_id=book_id, status="cancelled")
        raise ToolError("unexpected elicitation outcome")  # pragma: no cover

    # ---- progress and logging -------------------------------------------------------
    @mcp.tool()
    async def rebuild_index(ctx: Context) -> IndexReport:
        """Rebuild the search index, reporting progress per book."""
        books = cat.all()
        for i, book in enumerate(books, start=1):
            await anyio.sleep(0)  # stand-in for real work; also a cancellation point
            # progress must strictly increase; total is optional (omit it when unknown).
            await ctx.report_progress(i, len(books), f"indexed {book.id}")
            # Operator logging: stdlib -> stderr. Never print() in a stdio server.
            log.debug("indexed %s", book.id)
        # Protocol logging (notifications/message) is deprecated by 2026-07-28 (SEP-2577)
        # but hosts built on older specs still display it. On a modern connection it is
        # only delivered when the client opted in with a log level for this request.
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", MCPDeprecationWarning)
            await ctx.info(f"index rebuilt: {len(books)} books")
            await ctx.debug("debug detail the client did not ask for")
        return IndexReport(indexed=len(books))

    # ---- cancellation ---------------------------------------------------------------
    @mcp.tool()
    async def export_catalogue(
        delay_per_book: Annotated[float, Field(ge=0, le=5)] = 0.0,
    ) -> ExportReport:
        """Export every book slowly (a long-running tool that must clean up when cancelled)."""
        ops.exports_started += 1
        handle = ops.exports_started
        ops.open_export_handles.add(handle)  # think: a temp file, a DB cursor, a lock
        try:
            for _ in cat.all():
                await anyio.sleep(delay_per_book)  # cancellation is delivered at an await
            ops.exports_finished += 1
            return ExportReport(exported=len(cat.all()))
        finally:
            # A cancelled task cancels every further await too: cleanup that awaits needs
            # a shield, and a shielded block needs a deadline so it cannot hang forever.
            with anyio.move_on_after(5, shield=True):
                await anyio.sleep(0)  # e.g. await release_lock()
                ops.open_export_handles.discard(handle)
                ops.exports_cleaned_up += 1

    return mcp, ops
