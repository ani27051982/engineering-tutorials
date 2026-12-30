"""Three keys for three kinds of doors: customers, operators, and calls between the services.

A login is ``payload.signature``, both in base64. It says who, what they may do, and until when. A call between services
is signed for one receiver, one method, one path and one body. It is refused when it is older than ten seconds, and when
the receiver has had it before. A receiver that has just started again remembers nothing: if the key is still the same,
a call could be repeated there for those ten seconds. The keys come from the environment or are made at the start; none
is in the repository.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import base64
import binascii
import hashlib
import hmac
import json
import secrets
from collections import OrderedDict
from collections.abc import Mapping
from dataclasses import dataclass
from typing import Any

#: A signed call is refused when it is this many seconds older, or newer, than the clock of the receiver.
CALL_AGE = 10.0
#: How long a login lasts.
LOGIN_SECONDS = 900.0


class Refused(Exception):
    """A signature or a login that is not good. The reason is one word, for the log and for the client."""


@dataclass(frozen=True)
class Keys:
    """One key for each kind of door, so that a stolen one opens only its own."""

    login: bytes
    admin: bytes
    hop: bytes

    @classmethod
    def from_env(cls, env: Mapping[str, str]) -> Keys:
        """``LOGIN_KEY``, ``ADMIN_KEY`` and ``HOP_KEY``. What is missing is random, and gone with this process."""
        def key(name: str) -> bytes:
            given = env.get(name, "")
            if given and len(given) < 32:
                raise ValueError(f"{name} needs at least 32 characters")
            return given.encode() or secrets.token_bytes(32)

        return cls(key("LOGIN_KEY"), key("ADMIN_KEY"), key("HOP_KEY"))


def _mac(key: bytes, text: bytes) -> bytes:
    return hmac.new(key, text, hashlib.sha256).digest()


def make_login(key: bytes, name: str, now: float, seconds: float = LOGIN_SECONDS, **claims: str) -> str:
    """A login for ``name``. ``claims`` are the kind of a customer or the role of an operator."""
    payload = json.dumps({"name": name, "until": now + seconds, **claims}, sort_keys=True).encode()
    return ".".join(base64.urlsafe_b64encode(part).decode() for part in (payload, _mac(key, payload)))


def read_login(key: bytes, header: str | None, now: float) -> dict[str, Any]:
    """The claims in ``Authorization: Bearer <login>``. Raises :class:`Refused` with ``login`` or ``login_expired``."""
    kind, _, token = (header or "").partition(" ")
    payload, _, signature = token.partition(".")
    try:
        body, mac = base64.urlsafe_b64decode(payload), base64.urlsafe_b64decode(signature)
    except (binascii.Error, ValueError):
        raise Refused("login") from None
    # The signature comes first. Nothing inside is read before it is known who wrote it.
    if kind.lower() != "bearer" or not hmac.compare_digest(mac, _mac(key, body)):
        raise Refused("login")
    claims = json.loads(body)
    if now >= claims["until"]:
        raise Refused("login_expired")
    return claims


def sign_call(key: bytes, to: str, path: str, body: bytes, now: float, method: str = "POST") -> str:
    """The header ``X-Signature`` of one call to one service. No two calls have the same one, also if they say the same."""
    stamp = f"{now:.3f}-{secrets.token_hex(8)}"
    return f"{stamp}:{_mac(key, _text(to, method, path, stamp, body)).hex()}"


def check_call(key: bytes, to: str, path: str, body: bytes, header: str | None, now: float, method: str = "POST") -> str:
    """Raise :class:`Refused` unless the call was signed for this service, method, path and body just now. The result is
    the stamp of the call, for :class:`Once`."""
    stamp, _, mac = (header or "").partition(":")
    if not hmac.compare_digest(mac.encode(), _mac(key, _text(to, method, path, stamp, body)).hex().encode()):
        raise Refused("unsigned")
    if abs(now - float(stamp.rpartition("-")[0])) > CALL_AGE:
        raise Refused("old_signature")
    return stamp


def _text(to: str, method: str, path: str, stamp: str, body: bytes) -> bytes:
    return b"\n".join((to.encode(), method.encode(), path.encode(), stamp.encode(), body))


class Once:
    """The signed calls that a service has had, for as long as their signatures are good. Only what was signed well comes in
    here, so nobody else can fill it."""

    def __init__(self, most: int = 100_000) -> None:
        """At most ``most`` calls are remembered. That is five thousand a second."""
        self._most = most
        self._had: OrderedDict[str, float] = OrderedDict()

    def check(self, stamp: str, now: float) -> None:
        """Raise :class:`Refused` if this call was here before."""
        while self._had and (len(self._had) >= self._most or next(iter(self._had.values())) < now - 2 * CALL_AGE):
            self._had.popitem(last=False)
        if stamp in self._had:
            raise Refused("repeated")
        self._had[stamp] = now
