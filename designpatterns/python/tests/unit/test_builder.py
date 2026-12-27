"""Unit tests for the Builder pattern (creational/builder).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import dataclasses
from collections.abc import Callable

import pytest

from creational.builder import DEFAULT_TIMEOUT_MS, HttpRequestBuilder, RequestBuildError

pytestmark = pytest.mark.unit

URL = "https://api.example.com/users"


def test_defaults() -> None:
    request = HttpRequestBuilder().url(URL).build()
    assert request.method == "GET"
    assert request.timeout_ms == DEFAULT_TIMEOUT_MS
    assert request.body is None
    assert dict(request.headers) == {}
    assert request.full_url() == URL


def test_full_request_with_every_part() -> None:
    request = (
        HttpRequestBuilder()
        .method("post")
        .url(URL)
        .header("Content-Type", "application/json")
        .query_param("dry run", "yes&no")
        .body('{"name": "Ann"}')
        .timeout_ms(500)
        .build()
    )
    assert request.method == "POST"
    assert request.headers["Content-Type"] == "application/json"
    assert request.body == '{"name": "Ann"}'
    assert request.timeout_ms == 500
    # Query values are URL-encoded, so a space and "&" cannot break the URL.
    assert request.full_url() == URL + "?dry+run=yes%26no"


def test_full_url_appends_to_existing_query_string() -> None:
    request = HttpRequestBuilder().url(URL + "?a=1").query_param("b", "2").build()
    assert request.full_url() == URL + "?a=1&b=2"


def test_query_goes_before_the_fragment() -> None:
    request = HttpRequestBuilder().url(URL + "#top?x").query_param("b", "2").build()
    assert request.full_url() == URL + "?b=2#top?x"


def test_missing_url_is_rejected() -> None:
    with pytest.raises(RequestBuildError, match="url is required"):
        HttpRequestBuilder().build()


def test_body_on_get_is_rejected() -> None:
    with pytest.raises(RequestBuildError, match="must not have a body"):
        HttpRequestBuilder().url(URL).body("x").build()


@pytest.mark.parametrize(
    "configure",
    [
        lambda b: b.url("ftp://example.com"),
        lambda b: b.url(URL).method("TELEPORT"),
        lambda b: b.url(URL).timeout_ms(0),
    ],
    ids=["non-http-url", "unknown-method", "zero-timeout"],
)
def test_other_invalid_requests(configure: Callable[[HttpRequestBuilder], HttpRequestBuilder]) -> None:
    with pytest.raises(RequestBuildError):
        configure(HttpRequestBuilder()).build()


def test_built_request_is_immutable() -> None:
    request = HttpRequestBuilder().url(URL).header("A", "1").build()
    with pytest.raises(dataclasses.FrozenInstanceError):
        request.url = "https://evil.example.com"  # type: ignore[misc]
    with pytest.raises(TypeError):
        request.headers["A"] = "2"  # type: ignore[index]


def test_builder_reuse_does_not_change_earlier_requests() -> None:
    builder = HttpRequestBuilder().url(URL).header("A", "1")
    first = builder.build()
    builder.header("A", "2").header("B", "3")
    second = builder.build()
    assert dict(first.headers) == {"A": "1"}
    assert dict(second.headers) == {"A": "2", "B": "3"}


def test_header_names_ignore_case_so_the_last_value_wins() -> None:
    builder = HttpRequestBuilder().url(URL).header("accept", "text/html").header("X-Id", "1")
    request = builder.header("Accept", "application/json").build()
    assert dict(request.headers) == {"X-Id": "1", "Accept": "application/json"}
