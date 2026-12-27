"""Builder: assemble an immutable ``HttpRequest`` step by step.

A request has many optional parts (headers, query parameters, body, timeout).
A constructor with eight parameters is hard to read and easy to get wrong; the
builder lets callers set only what they need, in any order, and runs all
validation once in :meth:`HttpRequestBuilder.build`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass
from types import MappingProxyType
from urllib.parse import urlencode


class RequestBuildError(ValueError):
    """Raised by :meth:`HttpRequestBuilder.build` when the request is invalid."""


#: HTTP methods the builder accepts.
ALLOWED_METHODS = frozenset({"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
#: Methods for which a request body is not allowed in this tutorial.
METHODS_WITHOUT_BODY = frozenset({"GET", "HEAD"})
DEFAULT_TIMEOUT_MS = 30_000


@dataclass(frozen=True)
class HttpRequest:
    """An immutable, validated HTTP request. Build it with :class:`HttpRequestBuilder`.

    ``headers`` and ``query_params`` are read-only mappings, so a request
    cannot change after it was validated.
    """

    method: str
    url: str
    headers: Mapping[str, str]
    query_params: Mapping[str, str]
    body: str | None
    timeout_ms: int

    def full_url(self) -> str:
        """Return the URL with the query string (parameters URL-encoded), before any ``#fragment``."""
        if not self.query_params:
            return self.url
        # A client never sends what follows "#", so the query goes in front of it.
        base, hash_sign, fragment = self.url.partition("#")
        separator = "&" if "?" in base else "?"
        return f"{base}{separator}{urlencode(dict(self.query_params))}{hash_sign}{fragment}"


class HttpRequestBuilder:
    """Fluent builder for :class:`HttpRequest`.

    Every setter returns ``self`` so calls can be chained. The builder can be
    reused: :meth:`build` copies the collected state, so later changes to the
    builder never affect requests already built.

    Example:
        >>> req = (HttpRequestBuilder().url("https://api.example.com/users")
        ...        .header("Accept", "application/json").query_param("page", "2").build())
        >>> req.full_url()
        'https://api.example.com/users?page=2'
    """

    def __init__(self) -> None:
        """Start with method GET, no URL and the default timeout."""
        self._method = "GET"
        self._url: str | None = None
        self._headers: dict[str, str] = {}
        self._query: dict[str, str] = {}
        self._body: str | None = None
        self._timeout_ms = DEFAULT_TIMEOUT_MS

    def method(self, method: str) -> HttpRequestBuilder:
        """Set the HTTP method (case-insensitive; stored upper-case)."""
        self._method = method.upper()
        return self

    def url(self, url: str) -> HttpRequestBuilder:
        """Set the target URL (required)."""
        self._url = url
        return self

    def header(self, name: str, value: str) -> HttpRequestBuilder:
        """Add or replace a header.

        HTTP header names ignore case, so ``Accept`` replaces ``accept``; the
        name is kept as written last.
        """
        self._headers = {k: v for k, v in self._headers.items() if k.lower() != name.lower()}
        self._headers[name] = value
        return self

    def query_param(self, name: str, value: str) -> HttpRequestBuilder:
        """Add or replace a query parameter."""
        self._query[name] = value
        return self

    def body(self, body: str) -> HttpRequestBuilder:
        """Set the request body."""
        self._body = body
        return self

    def timeout_ms(self, timeout_ms: int) -> HttpRequestBuilder:
        """Set the timeout in milliseconds (must be positive)."""
        self._timeout_ms = timeout_ms
        return self

    def build(self) -> HttpRequest:
        """Validate the collected parts and return an immutable request.

        Raises:
            RequestBuildError: if the URL is missing or not http(s), the method
                is unknown, a GET/HEAD has a body, or the timeout is not positive.
        """
        if not self._url:
            raise RequestBuildError("url is required")
        if not self._url.startswith(("http://", "https://")):
            raise RequestBuildError(f"url must start with http:// or https://: {self._url!r}")
        if self._method not in ALLOWED_METHODS:
            raise RequestBuildError(f"unsupported method {self._method!r}")
        if self._body is not None and self._method in METHODS_WITHOUT_BODY:
            raise RequestBuildError(f"{self._method} request must not have a body")
        if self._timeout_ms <= 0:
            raise RequestBuildError("timeout_ms must be positive")
        # Copy the dicts: the builder may keep being used after build().
        return HttpRequest(
            method=self._method,
            url=self._url,
            headers=MappingProxyType(dict(self._headers)),
            query_params=MappingProxyType(dict(self._query)),
            body=self._body,
            timeout_ms=self._timeout_ms,
        )


def main() -> None:
    """Demo: build requests step by step, reuse the builder, and see validation fail.

    Run from ``designpatterns/python``::

        python3 -m creational.builder.http_request
    """
    print("== Builder (HttpRequestBuilder) ==")
    builder = (
        HttpRequestBuilder()
        .url("https://api.example.com/users")
        .header("Accept", "application/json")
        .query_param("page", "2")
        .query_param("q", "ana smith")
    )
    get = builder.build()
    print(f"GET with header and query -> {get.method} {get.full_url()} headers={dict(get.headers)}")
    print(f"default timeout -> {get.timeout_ms} ms")
    # Same builder, more settings: the request built above does not change.
    post = builder.method("post").body('{"name": "Ana"}').timeout_ms(5_000).build()
    print(f"reuse builder as POST -> {post.method} body={post.body} timeout={post.timeout_ms} ms")
    print(f"first request unchanged -> {get.method}, body={get.body}")
    minimal = HttpRequestBuilder().url("http://localhost/health").build()
    print(f"only a url (edge case) -> {minimal.method} {minimal.full_url()} (no query string)")
    try:
        get.headers["X-Debug"] = "1"  # type: ignore[index]
    except TypeError as exc:
        print(f"change headers after build -> error: {exc}")
    for label, bad in (
        ("no url", HttpRequestBuilder()),
        ("GET with body", HttpRequestBuilder().url("https://x.io").body("hi")),
        ("ftp url", HttpRequestBuilder().url("ftp://x.io")),
    ):
        try:
            bad.build()
        except RequestBuildError as exc:
            print(f"build() {label} -> error: {exc}")


if __name__ == "__main__":
    main()
