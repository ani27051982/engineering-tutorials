"""Lesson 05: OAuth-style bearer tokens for the HTTP server, with a local fake issuer.

Author: Animesh Kumar Dubey

In OAuth terms the MCP server is a *resource server*: it never signs anyone in and never
issues tokens, it only verifies them. `FakeAuthorizationServer` is a clearly labelled
STAND-IN for a real identity provider (Keycloak, Entra, Auth0, ...): it mints compact
HMAC-signed tokens so the tests run offline. `HmacTokenVerifier` is the part you would
really write: check signature, issuer, expiry and audience, then hand the SDK an
`AccessToken`. In production that is JWT verification against the IdP's JWKS, or an
RFC 7662 introspection call.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import time
from collections.abc import Callable
from dataclasses import dataclass, field

from mcp.server.auth.provider import AccessToken, TokenVerifier

ISSUER = "https://auth.library.example"
READ = "catalogue:read"
WRITE = "catalogue:write"


def _b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def _unb64(text: str) -> bytes:
    return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


@dataclass
class FakeAuthorizationServer:
    """STAND-IN identity provider: issues `<claims>.<signature>` tokens signed with a shared key."""

    secret: bytes = b"tutorial-only-secret-never-ship-this-0001"
    issuer: str = ISSUER
    clock: Callable[[], float] = field(default=time.time)

    def issue(self, *, client_id: str, subject: str, scopes: list[str], audience: str, ttl: int = 300) -> str:
        now = int(self.clock())
        claims = {
            "iss": self.issuer,
            "sub": subject,
            "client_id": client_id,
            "scope": " ".join(scopes),
            "aud": audience,  # RFC 8707: the resource (MCP endpoint URL) the token is FOR
            "iat": now,
            "exp": now + ttl,
        }
        body = _b64(json.dumps(claims, separators=(",", ":"), sort_keys=True).encode())
        return f"{body}.{self.sign(body)}"

    def sign(self, body: str) -> str:
        return _b64(hmac.new(self.secret, body.encode(), hashlib.sha256).digest())


@dataclass
class HmacTokenVerifier(TokenVerifier):
    """Verifies tokens from FakeAuthorizationServer. Returns None for anything not fully valid.

    The SDK turns None into HTTP 401 with a WWW-Authenticate header that points at the
    protected-resource metadata; the request never reaches MCP. Never raise from here and
    never explain *why* a token failed to the caller: that is an oracle for attackers.
    """

    issuer: FakeAuthorizationServer
    clock: Callable[[], float] = field(default=time.time)
    leeway_seconds: int = 30
    rejected: list[str] = field(default_factory=list)  # reasons, for the operator log / tests

    async def verify_token(self, token: str) -> AccessToken | None:
        try:
            body, signature = token.split(".")
        except ValueError:
            return self._reject("malformed")
        # Constant-time comparison: a plain == leaks how many leading bytes matched. On bytes, because
        # compare_digest() raises TypeError for a str with non-ASCII characters.
        if not hmac.compare_digest(signature.encode(), self.issuer.sign(body).encode()):
            return self._reject("bad signature")
        try:
            claims = json.loads(_unb64(body))
        except ValueError:
            return self._reject("bad claims")
        if claims.get("iss") != self.issuer.issuer:
            return self._reject("wrong issuer")
        if int(claims.get("exp", 0)) + self.leeway_seconds < self.clock():
            return self._reject("expired")
        try:
            return AccessToken(
                token=token,
                client_id=claims["client_id"],
                scopes=claims.get("scope", "").split(),
                # The SDK compares expires_at with the clock once more, without a leeway of its own.
                expires_at=int(claims["exp"]) + self.leeway_seconds,
                # The SDK compares this with AuthSettings.resource_server_url when
                # validate_token_resource=True: a token minted for another server is refused.
                resource=claims.get("aud"),
                subject=claims.get("sub"),
                claims={"iss": claims["iss"]},
            )
        except (KeyError, ValueError):  # signed, but not the claims we expect
            return self._reject("bad claims")

    def _reject(self, reason: str) -> None:
        self.rejected.append(reason)
        return None
