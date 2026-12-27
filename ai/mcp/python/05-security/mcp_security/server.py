"""Lesson 05: the library server as an OAuth resource server with per-tool scopes.

Author: Animesh Kumar Dubey

Layers, outermost first:
  1. HTTP transport security: Host/Origin allow-list (DNS rebinding protection, on by default
     for 127.0.0.1), request body size limit.
  2. Bearer-token auth (SDK): no valid token -> 401 + WWW-Authenticate pointing at the
     RFC 9728 protected-resource metadata; token for another audience -> 401; token missing
     the server-wide `catalogue:read` scope -> 403.
  3. ScopePolicy middleware (ours): tools the caller has no scope for are hidden from
     tools/list AND refused on tools/call. Hiding alone is not security; refusing alone
     leaves the model trying tools it can never use. Do both.
  4. Input validation: JSON Schema constraints on every argument, checked before the
     function runs; the SDK also rejects path traversal in resource template parameters.
"""

from __future__ import annotations

import re
import unicodedata
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Annotated, Any

from mcp import MCPError
from mcp.server.auth.middleware.auth_context import get_access_token
from mcp.server.auth.provider import AccessToken
from mcp.server.auth.settings import AuthSettings
from mcp.server.context import CallNext, HandlerResult, ServerRequestContext
from mcp.server.mcpserver import MCPServer
from mcp.server.mcpserver.exceptions import ToolError
from mcp.types import INVALID_REQUEST, ToolAnnotations
from pydantic import AfterValidator, AnyHttpUrl, BaseModel, Field
from starlette.applications import Starlette

from first_server.catalogue import Catalogue
from first_server.server import build_server
from mcp_security.auth import ISSUER, READ, WRITE, HmacTokenVerifier

# Which scope each tool needs. A tool missing from the map is denied (fail closed).
TOOL_SCOPES: dict[str, str] = {
    "search_books": READ,
    "reserve_book": WRITE,
    "suggest_purchase": WRITE,
}


@dataclass
class ScopePolicy:
    """MCP-level middleware enforcing TOOL_SCOPES for the caller's access token.

    `token_provider` defaults to the SDK's per-request context variable; unit tests inject
    a fake. Note: MCPServer middleware is marked provisional in mcp 2.x (the signature may
    change in a minor release), so pin the SDK version and keep a test on this behaviour.
    """

    scopes: dict[str, str] = field(default_factory=lambda: dict(TOOL_SCOPES))
    token_provider: Callable[[], AccessToken | None] = get_access_token

    def allowed(self, tool_name: str) -> bool:
        token = self.token_provider()
        needed = self.scopes.get(tool_name)
        return token is not None and needed is not None and needed in token.scopes

    async def __call__(self, ctx: ServerRequestContext[Any, Any], call_next: CallNext) -> HandlerResult:
        if ctx.method == "tools/call":
            name = (ctx.params or {}).get("name", "")
            if not self.allowed(name):
                needed = self.scopes.get(name, "(no scope grants this tool)")
                raise MCPError(
                    code=INVALID_REQUEST,
                    message=f"insufficient_scope: {name!r} requires {needed}",
                    data={"required_scope": needed},
                )
        result = await call_next(ctx)
        if ctx.method == "tools/list":
            # call_next hands back the finished wire form: filter it, keep the envelope.
            wire = result.model_dump(by_alias=True, mode="json", exclude_none=True) if isinstance(result, BaseModel) else dict(result or {})
            wire["tools"] = [t for t in wire.get("tools", []) if self.allowed(t["name"])]
            return wire
        return result


ISBN13 = re.compile(r"^97[89]\d{10}$")
# Unicode categories: control (line breaks and tabs too), format (zero-width, bidi, tag characters),
# line and paragraph separators.
HIDING_CATEGORIES = {"Cc", "Cf", "Zl", "Zp"}


def no_control_chars(value: str) -> str:
    """Reject characters that hide text from humans reviewing logs, or fake a second log line."""
    if any(unicodedata.category(c) in HIDING_CATEGORIES for c in value):
        raise ValueError("control or invisible formatting characters are not allowed")
    return value


def isbn13_checksum(value: str) -> str:
    """Semantic validation the schema pattern cannot express: the ISBN-13 check digit."""
    total = sum(int(d) * (1 if i % 2 == 0 else 3) for i, d in enumerate(value[:12]))
    if (10 - total % 10) % 10 != int(value[12]):
        raise ValueError("ISBN-13 check digit does not match")
    return value


SafeText = Annotated[str, AfterValidator(no_control_chars)]


class PurchaseSuggestion(BaseModel):
    isbn: str
    title: str
    copies: int
    queue_position: int


def build_secure_server(
    resource_url: str,
    verifier: HmacTokenVerifier,
    *,
    catalogue: Catalogue | None = None,
    policy: ScopePolicy | None = None,
) -> MCPServer:
    """Lesson 01's tools behind auth and scopes, plus one strictly validated write tool."""
    suggestions: list[PurchaseSuggestion] = []
    mcp = build_server(
        catalogue,
        token_verifier=verifier,
        auth=AuthSettings(
            issuer_url=AnyHttpUrl(ISSUER),
            resource_server_url=AnyHttpUrl(resource_url),  # the exact URL clients connect to
            required_scopes=[READ],  # every request needs at least read access
            validate_token_resource=True,  # refuse tokens minted for a different server
        ),
        middleware=[policy if policy is not None else ScopePolicy()],
    )

    @mcp.tool(annotations=ToolAnnotations(read_only_hint=False, open_world_hint=False))
    def suggest_purchase(
        isbn: Annotated[str, Field(pattern=ISBN13.pattern, description="ISBN-13, digits only.")],
        title: Annotated[SafeText, Field(min_length=1, max_length=120)],
        copies: Annotated[int, Field(ge=1, le=5)] = 1,
    ) -> PurchaseSuggestion:
        """Suggest a book for the library to buy. Requires the catalogue:write scope."""
        try:
            isbn13_checksum(isbn)
        except ValueError as exc:
            raise ToolError(str(exc)) from exc
        suggestion = PurchaseSuggestion(isbn=isbn, title=title, copies=copies, queue_position=len(suggestions) + 1)
        suggestions.append(suggestion)
        return suggestion

    return mcp


def build_secure_app(resource_url: str, verifier: HmacTokenVerifier, **kwargs: Any) -> Starlette:
    """The Streamable HTTP app. Auth only exists over HTTP: stdio and in-memory never see it."""
    return build_secure_server(resource_url, verifier, **kwargs).streamable_http_app()
