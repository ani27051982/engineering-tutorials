"""Example 1: one request from the door to the log, step by step, and requests that should not get through.

These run through the real doors, without a network between them.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
from dataclasses import replace
from typing import Any

from serving.doors import CustomerDoor, ModelDoor, Request, Response, Stream
from serving.keys import Keys, make_login
from serving.settings import LARGE, MINUTE, Limits, Scaling, Settings
from serving.system import System

#: The keys of the examples. A real one is random and nobody reads it anywhere.
KEYS = Keys(b"L" * 32, b"A" * 32, b"H" * 32)
SETTINGS = Settings(servers=1, scaling=Scaling(signal=None), limits=Limits(tokens=20_000, running=5))


class Reception:
    """A door to knock on, and what it has answered."""

    def __init__(self, settings: Settings = SETTINGS) -> None:
        self.system = System(settings)
        self.door = CustomerDoor(self.system.gateway, KEYS, lambda: "", {"assistant": " ".join(f"rule-{n:03d}" for n in range(300))})

    def login(self, name: str, kind: str = "chat", seconds: float = 900.0) -> str:
        """A login that is good for so many seconds."""
        return "Bearer " + make_login(KEYS.login, name, self.system.loop.now, seconds, kind=kind)

    def ask(self, login: str | None, body: Any, **headers: str) -> list[Response]:
        """Send a question. The list has the answer as soon as there is one."""
        answers: list[Response] = []
        given = {name.replace("_", "-"): value for name, value in headers.items()}
        if login is not None:
            given["authorization"] = login
        self.door.handle(Request("POST", "/v1/answers", given, json.dumps(body).encode()), answers.append)
        return answers

    def finish(self, login: str | None, body: Any, **headers: str) -> Response:
        """Send a question and wait for everything."""
        answers = self.ask(login, {**body, "stream": False}, **headers)
        self.system.loop.run_until(self.system.loop.now + 120)
        return answers[0]


def _prompt(words: int, tag: str) -> str:
    return " ".join(f"{tag}{n}" for n in range(words))


def one_request() -> dict[str, Any]:
    """Mia asks something with 947 words of context, and then something about the answer. Noor is being answered."""
    counter = Reception()
    system, loop = counter.system, counter.system.loop
    server = system.fleet.servers()[0]
    noor, mia = counter.login("noor"), counter.login("mia")
    counter.ask(noor, {"prompt": _prompt(97, "n") + " write 40 words"})
    loop.run_until(0.3)
    steps: list[dict[str, Any]] = []
    server.watch = steps.append
    limiter = system.gateway.limiter
    left = [{"when": "before", "tokens_left": limiter.look("mia", loop.now)["tokens_left"]}]
    came, question = loop.now, _prompt(947, "m") + " write 12 words"
    answers = counter.ask(mia, {"prompt": question, "largest": 500})
    left.append({"when": "after the question", "tokens_left": limiter.look("mia", loop.now)["tokens_left"]})
    while not any(entry["customer"] == "mia" for entry in system.usage.store.last(10)):
        loop.run_until(loop.next_time() or loop.now)
    left.append({"when": "at the end", "tokens_left": limiter.look("mia", loop.now)["tokens_left"]})
    # The bucket fills up while time passes. The rest of the difference is what was taken at the door and not used.
    brought = SETTINGS.limits.tokens * (loop.now - came) / MINUTE
    loop.run_until(5.0)
    server.watch = None
    stream = answers[0].body
    assert isinstance(stream, Stream)
    events = stream.take(0)[0].decode().strip().split("\n\n")
    said = [json.loads(e.split("data: ")[1])["word"] for e in events if e.startswith("event: word")]
    line = next(entry for entry in system.usage.store.last(10) if entry["customer"] == "mia")
    names = {"r-000001": "noor", "r-000002": "mia"}
    table = [
        {
            "at_ms": round(1_000 * (s["at"] - came), 1),
            "step_ms": round(1_000 * s["step"], 1),
            "read": s["read"].get("r-000002", 0),
            "wrote": [names[i] for i in s["written"]],
            "held": s["held"],
            "used": s["used"],
            "batch": sorted({names[i] for i in (*s["written"], *s["read"])}),
        }
        for s in steps
        if s["at"] >= came
    ]
    again = counter.finish(mia, {"prompt": f"{question} {' '.join(said)} and what about the last one ? write 5 words", "largest": 500})
    return {
        "steps": table[:17],
        "said": said,
        "first_events": events[:2],
        "last_event": events[-1],
        "log": line,
        "limit": left,
        "brought_by_time": round(brought),
        "again": {k: again.body[k] for k in ("prompt_tokens", "cached_tokens", "words")},
    }


def front_door() -> dict[str, Any]:
    """Requests that should not get through, or not as they wish."""
    rows: list[dict[str, Any]] = []

    def row(who: str, what: str, response: Response, **more: Any) -> None:
        body = response.body if isinstance(response.body, dict) else {}
        rows.append(
            {
                "who": who,
                "what": what,
                "status": response.status,
                "answer": body.get("error", body.get("finish")),
                **more,
                **({"retry_after": response.headers["Retry-After"]} if "Retry-After" in response.headers else {}),
            }
        )

    counter = Reception()
    small = {"prompt": "hello write 5 words"}
    row("nobody", "a question without a login", counter.finish(None, small))
    early = counter.login("mia", seconds=60)
    counter.system.loop.run_until(counter.system.loop.now + 61)
    row("mia", "a login that ended a second ago", counter.finish(early, small))
    good = counter.login("mia", "job")
    payload, _, mac = good.partition(".")
    other = counter.login("mia", "chat").partition(".")[0]
    row("mia", "a login for batch work, changed to one for chats", counter.finish(f"{other}.{mac}", small))
    answer = counter.finish(good, small, x_priority="chat", x_customer="noor")
    line = counter.system.usage.store.last(1)[0]
    row("mia", "a job, with the headers X-Priority: chat and X-Customer: noor", answer, logged_as=f"{line['customer']}, {line['kind']}")

    counter = Reception()
    mia, noor = counter.login("mia", seconds=9_000), counter.login("noor", seconds=9_000)
    row("mia", "a prompt of 58,001 tokens and up to 2,000 words", counter.finish(mia, {"prompt": _prompt(58_001, "x")}))
    row("mia", "19,000 tokens and up to 2,000 words, with a limit of 20,000 a minute", counter.finish(mia, {"prompt": _prompt(19_000, "x")}))
    waiting = [counter.ask(mia, {"prompt": f"question {n} write 30 words", "largest": 1_990}) for n in range(5)]
    waiting += [counter.ask(mia, {"prompt": f"question {n} write 30 words", "largest": 1_990}) for n in range(5, 7)]
    row("mia", "a sixth question while five are running", waiting[5][0])
    counter.system.loop.run_until(counter.system.loop.now + 60)
    big = [counter.ask(mia, {"prompt": _prompt(8_000, f"d{n}-") + " write 200 words", "largest": 1_500}) for n in range(3)]
    row("mia", "a third question of 8,000 tokens and up to 1,500 words in the same second", big[2][0])
    counter.system.loop.run_until(counter.system.loop.now + 120)

    secret = {"prompt": _prompt(600, "secret") + " write 5 words"}
    for who, login, what in (
        ("mia", mia, "a prompt of 603 tokens"),
        ("mia", mia, "the same again"),
        ("noor", noor, "word for word the same prompt as mia"),
    ):
        begin = counter.system.loop.now
        answer = counter.finish(login, secret)
        first = counter.system.usage.store.last(1)[0]["first"]
        row(who, what, answer, cached=answer.body["cached_tokens"], first_ms=round(1_000 * first))
        assert counter.system.loop.now > begin
    for who, login in (("mia", mia), ("noor", noor)):
        answer = counter.finish(login, {"beginning": "assistant", "prompt": f"hello from {who} write 5 words"})
        row(who, "a question after the published beginning of 300 tokens", answer, cached=answer.body["cached_tokens"])

    server = counter.system.fleet.servers()[0]
    inside: list[Response] = []
    ModelDoor(server, KEYS).handle(Request("POST", "/write", {}, b"{}"), inside.append)
    row("inside the network", "work for a model server, unsigned", inside[0])
    return {
        "rows": rows,
        "limit_tokens_min": SETTINGS.limits.tokens,
        "limit_running": SETTINGS.limits.running,
        "memory": LARGE.memory,
        "largest": replace(SETTINGS).largest,
    }
