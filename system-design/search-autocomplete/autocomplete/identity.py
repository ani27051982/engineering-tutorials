"""Who is asking: a signed token that proves a user name.

A user's history is private and trending counts *distinct users*, so neither
may rest on a name that the caller just types. In a real product the user comes
from the signed-in session. This lesson has no sign-in, so it uses the smallest
thing with the same property: a token that only somebody who knows the server's
secret can make.

* The sign-in service (here: the server at start, for the demo user) calls
  :meth:`UserTokens.issue` once it knows who the user is.
* The browser sends the token in the ``Authorization: Bearer`` header, never in
  the URL: URLs end up in access logs and in caches.
* The server recomputes the token for the claimed name (HMAC-SHA256) and
  compares in constant time (:meth:`UserTokens.valid`).

The token has no expiry: whoever copies one can use it until the secret
changes. Real session tokens also carry an end time.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import hmac
import os
import secrets
from collections.abc import Mapping

#: Several server processes must accept each other's users, so they share this secret.
SECRET_VARIABLE = "AUTOCOMPLETE_USER_SECRET"

#: A short secret can be guessed offline from a single token.
MIN_SECRET_BYTES = 16


class UserTokens:
    """Issues and checks user tokens for one secret."""

    def __init__(self, secret: bytes) -> None:
        """``secret`` must be random and at least :data:`MIN_SECRET_BYTES` long: anyone can sign with an empty one."""
        if len(secret) < MIN_SECRET_BYTES:
            raise ValueError(f"the secret must have at least {MIN_SECRET_BYTES} bytes")
        self._secret = secret

    @classmethod
    def random(cls) -> UserTokens:
        """A fresh secret: tokens are good for this process only."""
        return cls(secrets.token_bytes(32))

    @classmethod
    def from_env(cls, environ: Mapping[str, str] = os.environ) -> UserTokens | None:
        """The secret from :data:`SECRET_VARIABLE`; None if it is unset or empty (an empty one is no secret)."""
        value = environ.get(SECRET_VARIABLE, "")
        return cls(value.encode()) if value else None

    def issue(self, user: str) -> str:
        """The token that proves ``user``."""
        # The fixed text in front keeps these tokens apart from anything else signed with the same secret.
        return hmac.new(self._secret, b"autocomplete user\0" + user.encode(), hashlib.sha256).hexdigest()

    def valid(self, user: str, token: str) -> bool:
        """True if ``token`` was issued for ``user`` with this secret."""
        return hmac.compare_digest(self.issue(user).encode(), token.encode("utf-8", "replace"))
