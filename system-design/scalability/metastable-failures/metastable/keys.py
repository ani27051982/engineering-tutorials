"""Four keys for four doors: customers, operators, calls between services, and orders of the guard.

A login is ``payload.signature``, both in base64, and says who, which group, and until when. A call between
services is signed for one receiver, one path and one body, and is old after ten seconds. The keys come from
the environment or are made at the start; none is in the repository.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import base64
import binascii
import hashlib
import hmac
import json
import secrets
from collections.abc import Mapping
from dataclasses import dataclass
from typing import Any

#: A signed call is refused when it is older (or newer) than this many seconds.
CALL_AGE = 10.0
#: How long a login lasts.
LOGIN_SECONDS = 900.0


class Refused(Exception):
    """A signature or a login that is not good. The reason is one word for the log and the client."""


@dataclass(frozen=True)
class Keys:
    """One key for each door, so that a stolen one opens only its own."""

    login: bytes
    admin: bytes
    hop: bytes
    control: bytes

    @classmethod
    def from_env(cls, env: Mapping[str, str]) -> Keys:
        """``LOGIN_KEY``, ``ADMIN_KEY``, ``HOP_KEY``, ``CONTROL_KEY``; what is missing is random for this process."""
        def key(name: str) -> bytes:
            given = env.get(name, "")
            if given and len(given) < 32:
                raise ValueError(f"{name} needs at least 32 characters")
            return given.encode() or secrets.token_bytes(32)

        return cls(key("LOGIN_KEY"), key("ADMIN_KEY"), key("HOP_KEY"), key("CONTROL_KEY"))


def _mac(key: bytes, text: bytes) -> bytes:
    return hmac.new(key, text, hashlib.sha256).digest()


def make_login(key: bytes, name: str, now: float, seconds: float = LOGIN_SECONDS, **claims: str) -> str:
    """A login for ``name``. ``claims`` are a customer's group or an operator's role."""
    payload = json.dumps({"name": name, "until": now + seconds, **claims}, sort_keys=True).encode()
    return ".".join(base64.urlsafe_b64encode(part).decode() for part in (payload, _mac(key, payload)))


def read_login(key: bytes, header: str | None, now: float) -> dict[str, Any]:
    """The claims of ``Authorization: Bearer <login>``. Raises :class:`Refused` with ``login`` or ``login_expired``."""
    kind, _, token = (header or "").partition(" ")
    payload, _, signature = token.partition(".")
    try:
        body, mac = base64.urlsafe_b64decode(payload), base64.urlsafe_b64decode(signature)
    except (binascii.Error, ValueError):
        raise Refused("login") from None
    # The signature comes first. Nothing inside the payload is read before it is known who wrote it.
    if kind != "Bearer" or not hmac.compare_digest(mac, _mac(key, body)):
        raise Refused("login")
    claims = json.loads(body)
    if now >= claims["until"]:
        raise Refused("login_expired")
    return claims


def sign_call(key: bytes, to: str, path: str, body: bytes, now: float) -> str:
    """The ``X-Signature`` of one call to one service."""
    stamp = f"{now:.3f}"
    return f"{stamp}:{_mac(key, _text(to, path, stamp, body)).hex()}"


def check_call(key: bytes, to: str, path: str, body: bytes, header: str | None, now: float) -> None:
    """Raise :class:`Refused` unless the call was signed for this service, this path and this body just now."""
    stamp, _, mac = (header or "").partition(":")
    if not hmac.compare_digest(mac.encode(), _mac(key, _text(to, path, stamp, body)).hex().encode()):
        raise Refused("unsigned")
    if abs(now - float(stamp)) > CALL_AGE:
        raise Refused("old_signature")


def _text(to: str, path: str, stamp: str, body: bytes) -> bytes:
    return b"\n".join((to.encode(), path.encode(), stamp.encode(), body))
