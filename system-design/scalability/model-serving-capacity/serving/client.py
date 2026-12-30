"""The other side of the wire: how a customer asks, and reads an answer while it is being written.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import socket
from collections.abc import Callable, Iterator
from dataclasses import dataclass, field
from typing import Any


def call(port: int, method: str, path: str, login: str = "", body: Any = None, **headers: str) -> tuple[int, dict[str, str], Any]:
    """One HTTP request that is answered at once: status, headers in lower case, decoded body."""
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=60)
    try:
        given = {"Authorization": f"Bearer {login}", **headers} if login else headers
        connection.request(method, path, None if body is None else json.dumps(body), given)
        response = connection.getresponse()
        raw = response.read()
        return (response.status, {k.lower(): v for k, v in response.getheaders()},
                json.loads(raw) if response.getheader("Content-Type") == "application/json" else raw.decode())
    finally:
        connection.close()


@dataclass
class Answer:
    """What a customer has of an answer. ``end`` is None if it has broken off without one."""

    status: int = 0
    headers: dict[str, str] = field(default_factory=dict)
    words: list[str] = field(default_factory=list)
    numbers: list[int] = field(default_factory=list)
    end: dict[str, Any] | None = None
    error: Any = None


def listen(port: int, login: str, body: dict[str, Any], heard: Callable[[Answer], bool | None] = lambda answer: None, **headers: str) -> Answer:
    """Ask, and read the events as they come. ``heard`` is called after each word; if it returns False, hang up."""
    answer = Answer()
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=60)
    try:
        connection.request("POST", "/v1/answers", json.dumps(body), {"Authorization": f"Bearer {login}", **headers})
        sock = connection.sock
        response = connection.getresponse()
        answer.status, answer.headers = response.status, {k.lower(): v for k, v in response.getheaders()}
        if response.getheader("Content-Type") != "text/event-stream":
            answer.error = json.loads(response.read())
            return answer
        for name, data in events(response):
            if name == "end":
                answer.end = data
                break
            answer.words.append(data["word"])
            answer.numbers.append(data["n"])
            if heard(answer) is False:
                sock.shutdown(socket.SHUT_RDWR)
                break
    except (OSError, http.client.HTTPException):
        pass  # it broke off, and ``end`` stays None
    finally:
        connection.close()
    return answer


def events(response: Any) -> Iterator[tuple[str, Any]]:
    """The complete events of a stream. One that broke off in the middle is not one."""
    name, data = "", ""
    while (line := response.readline()).endswith(b"\n"):
        text = line.decode().rstrip("\n")
        if text.startswith("event: "):
            name = text.removeprefix("event: ")
        elif text.startswith("data: "):
            data = text.removeprefix("data: ")
        elif name:
            yield name, json.loads(data)
            name = ""
