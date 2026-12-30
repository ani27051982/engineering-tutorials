"""What each service answers to a request, without any network in it.

A door gets a :class:`Request` and a function that takes the :class:`Response`, now or later. An answer that is written
word by word is a response whose body is a :class:`Stream`. ``handle`` returns how to give up, for a caller who hangs up.
The HTTP servers in :mod:`serving.live` only carry bytes. So example 1 and the unit tests can knock without a port.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import logging
import threading
from collections import deque
from collections.abc import Callable, Mapping, Sequence
from dataclasses import asdict, dataclass, field
from typing import Any

from serving.engine import ModelServer
from serving.gateway import Gateway
from serving.keys import Keys, Once, Refused, check_call, read_login
from serving.prompts import Text, split
from serving.router import Router
from serving.settings import BLOCK
from serving.work import End, Hangup, Work

LOG = logging.getLogger("serving")

#: A prompt that fills the whole memory, with room for words of eight letters.
MAX_BODY = 600_000
#: The same between the services. There the published beginning and the words that are written come on top.
MAX_WORK = 2 * MAX_BODY


@dataclass
class Request:
    """One HTTP request. Header names are in lower case."""

    method: str
    path: str
    headers: dict[str, str] = field(default_factory=dict)
    body: bytes = b""
    ready: Any = None  #: what :meth:`Door.prepare` has made of it, or the exception that it has met


class Stream:
    """The body of an answer that is still being written. One side pushes, the thread of the connection takes."""

    def __init__(self, kind: str) -> None:
        """``kind`` is the content type."""
        self.kind = kind
        self.state = "open"  #: then "done", or "cut" if it breaks off without an end
        self._parts: deque[bytes] = deque()
        self._change = threading.Condition()

    def push(self, part: bytes) -> None:
        """One part more."""
        with self._change:
            self._parts.append(part)
            self._change.notify_all()

    def close(self, state: str = "done") -> None:
        """Nothing more comes."""
        with self._change:
            if self.state == "open":
                self.state = state
            self._change.notify_all()

    def take(self, seconds: float) -> tuple[bytes, str]:
        """What has come, at the latest after so many real seconds, and the state after it."""
        with self._change:
            self._change.wait_for(lambda: self._parts or self.state != "open", timeout=seconds)
            parts = b"".join(self._parts)
            self._parts.clear()
            return parts, self.state


@dataclass
class Response:
    """One HTTP answer. A text is sent as it is, a :class:`Stream` part by part, and anything else as JSON."""

    status: int
    body: Any
    headers: dict[str, str] = field(default_factory=dict)


Respond = Callable[[Response], None]
Handle = Callable[[Any, Request, Respond], Hangup | None]


class Problem(Exception):
    """A request that is answered with an error and nothing else."""

    def __init__(self, status: int, error: str, message: str = "") -> None:
        """``error`` is a word for programs, ``message`` a sentence for people."""
        super().__init__(error)
        self.response = Response(status, {"error": error, **({"message": message} if message else {})})


def fields(body: bytes, **kinds: type | tuple[type, ...]) -> dict[str, Any]:
    """The JSON object in ``body``. Every field must be known and of its kind; none is required."""
    try:
        data = json.loads(body or b"{}")
    except (ValueError, RecursionError):
        raise Problem(400, "bad_request", "the body is not JSON") from None
    if not isinstance(data, dict):
        raise Problem(400, "bad_request", "the body has to be a JSON object")
    for name, value in data.items():
        # A field that nobody reads is a misunderstanding. Saying so is kinder than ignoring it.
        if name not in kinds:
            raise Problem(400, "bad_request", f"unknown field {name[:40]!r}")
        if not isinstance(value, kinds[name]) or (isinstance(value, bool) and kinds[name] is not bool):
            raise Problem(400, "bad_request", f"{name} has the wrong type")
        if isinstance(value, str):
            try:
                value.encode()
            except UnicodeEncodeError:  # JSON can spell half of a pair, like "\ud800", and that is no character
                raise Problem(400, "bad_request", f"{name} is not text") from None
    return data


def answer_problems(handle: Handle) -> Handle:
    """Turn the exceptions of a door into answers."""
    def safely(door: Any, request: Request, respond: Respond) -> Hangup | None:
        try:
            return handle(door, request, respond)
        except Problem as problem:
            respond(problem.response)
        except Refused as refused:
            respond(Response(401, {"error": str(refused)}))
        return None
    return safely


class Door:
    """What all doors have in common: a long body is read before anybody has to wait for it.

    ``handle`` runs under the one lock of the loop. A body of half a megabyte takes some milliseconds to parse, to split and
    to hash, and in that time no server could go on. So the thread of the connection calls ``prepare`` first, without the
    lock. Whoever has no lock to hold may call ``handle`` alone.
    """

    def prepare(self, request: Request) -> None:
        """Do what needs no state but the clock. What is wrong with the request is told by ``handle``. Only a mistake in the
        code is raised here, and then the caller answers 500."""
        try:
            request.ready = self._read(request)
        except (Problem, Refused) as wrong:
            request.ready = wrong

    def _read(self, request: Request) -> Any:
        """The part of a door that belongs here. The default is nothing."""
        return ()

    def _ready(self, request: Request) -> Any:
        if request.ready is None:
            self.prepare(request)
        if isinstance(request.ready, Exception):
            raise request.ready
        return request.ready


# -- for customers ---------------------------------------------------------------------------------------------
class CustomerDoor(Door):
    """The public side of the gateway: ``POST /v1/answers`` and ``GET /v1/usage``."""

    def __init__(self, gateway: Gateway, keys: Keys, metrics: Callable[[], str], beginnings: Mapping[str, str]) -> None:
        """``metrics`` writes the Prometheus text. ``beginnings`` are the published ones, name to text."""
        self._gateway, self._keys, self._metrics = gateway, keys, metrics
        self._beginnings = {name: split(text) for name, text in beginnings.items()}

    @answer_problems
    def handle(self, request: Request, respond: Respond) -> Hangup | None:
        """Answer one request of a customer."""
        path = request.path.partition("?")[0].rstrip("/")
        match request.method, path:
            case "GET", "/health":
                respond(Response(200, {"status": "ok"}))
            case "GET", "/metrics":
                respond(Response(200, self._metrics()))
            case "GET", "/v1/usage":
                name = self._login(request)["name"]
                try:
                    used = self._gateway.usage(name)
                except ConnectionError:
                    raise Problem(503, "usage_away", "what was used is not known just now") from None
                respond(Response(200, {"customer": name, **used,
                                       **self._gateway.limiter.look(name, self._gateway.loop.now)}))
            case "POST", "/v1/answers":
                work, streams = self._ready(request)
                teller = _Teller(self._gateway, work, streams, respond)
                return Pending(self._gateway.open(work.customer, work, teller), teller.begin)
            case _:
                raise Problem(404, "no_such_page")
        return None

    def _login(self, request: Request) -> dict[str, Any]:
        claims = read_login(self._keys.login, request.headers.get("authorization"), self._gateway.loop.now)
        if claims.get("kind") not in ("chat", "job"):
            raise Refused("login")  # well signed, but not for this door
        return claims

    def _read(self, request: Request) -> Any:
        if (request.method, request.path.partition("?")[0].rstrip("/")) != ("POST", "/v1/answers"):
            return ()
        # The login comes first. It says who this is and whether they may ask for chats. Headers such as X-Customer or
        # X-Priority end here; nobody reads them.
        login = self._login(request)
        given = fields(request.body, prompt=str, beginning=str, largest=int, stream=bool, job=bool, or_smaller=bool)
        words = split(given.get("prompt", ""))
        if not words:
            raise Problem(400, "bad_request", "prompt is missing or empty")
        public = self._beginnings.get(given.get("beginning", ""), [])
        if "beginning" in given and not public:
            raise Problem(400, "bad_request", "there is no published beginning with this name")
        most = self._gateway.settings.largest
        largest = given.get("largest", most)
        if not 1 <= largest <= most:
            raise Problem(400, "bad_request", f"largest is from 1 to {most}")
        # Anybody may ask for less than they are allowed, nobody for more.
        kind = "job" if given.get("job") or login["kind"] == "job" else "chat"
        name = login["name"]
        work = Work("", name, Text(name, [*public, *words], len(public)), largest, kind, smaller=given.get("or_smaller", True))
        return work, given.get("stream", True)


class Pending:
    """How to give up an answer that is not there yet, and how to begin it without its first word."""

    def __init__(self, hang_up: Hangup, begin: Callable[[], None]) -> None:
        """See :meth:`begin`."""
        self._hang_up, self.begin = hang_up, begin

    def __call__(self) -> End | None:
        """Hang up."""
        return self._hang_up()


class _Teller:
    """Tells a customer what the gateway hears: as events while it is written, or all at once at the end."""

    def __init__(self, gateway: Gateway, work: Work, streams: bool, respond: Respond) -> None:
        self._gateway, self._work, self._streams, self._respond = gateway, work, streams, respond
        self._stream: Stream | None = None
        self._said: list[str] = []

    def words(self, number: int, words: Sequence[str]) -> None:
        """Send them on. The status goes out with the first one: until then it may still become an error."""
        if not self._streams:
            self._said.extend(words)
            return
        self.begin()
        assert self._stream is not None
        for n, word in enumerate(words, number - len(words) + 1):
            self._stream.push(_event("word", {"n": n, "word": word}))

    def begin(self) -> None:
        """Send the status and the headers of a stream now. The connection calls this when it has been silent for so long that
        somebody on the way might take it for dead. An error after this is told in the last event."""
        if self._streams and self._stream is None:
            self._stream = Stream("text/event-stream")
            self._respond(Response(200, self._stream, {"X-Request-Id": self._work.id, "Cache-Control": "no-store"}))

    def ended(self, end: End) -> None:
        """The last event, or the whole answer, or an error."""
        body = {"id": self._work.id, "finish": end.finish, "model": end.model, "prompt_tokens": self._work.asked,
                "cached_tokens": end.cached, "words": end.written, "moves": end.moves}
        LOG.info(json.dumps({"service": "gateway", "customer": self._work.customer, "kind": self._work.kind, **body}))
        wait = None if end.answered else self._gateway.wait(self._work.customer, self._work, end.finish)
        if self._stream is not None:
            self._stream.push(_event("end", body if wait is None else {**body, "retry_after": wait}))
            self._stream.close()
            return
        headers = {"X-Request-Id": self._work.id}
        if end.answered:
            self._respond(Response(200, {**body, "answer": " ".join(self._said)}, headers))
            return
        if wait is not None:
            headers["Retry-After"] = str(wait)
        # What was written before it broke off belongs to the customer, who has asked for all of it at once.
        more = {"words": end.written, "answer": " ".join(self._said)} if self._said else {}
        self._respond(Response(self._gateway.status(end.finish), {"error": end.finish, **more}, headers))


def _event(name: str, data: Any) -> bytes:
    return f"event: {name}\ndata: {json.dumps(data)}\n\n".encode()


# -- between services --------------------------------------------------------------------------------------------
def work_to_json(work: Work) -> dict[str, Any]:
    """A piece of work as it travels. The words that are written already travel apart from the prompt."""
    text = work.prompt
    assert isinstance(text, Text)
    return {"id": work.id, "customer": work.customer, "kind": work.kind, "largest": work.largest, "smaller": work.smaller, "seen": work.seen,
            "prompt": " ".join(text.words[:text.asked]), "public": text.public, "said": text.words[text.asked:]}


def work_from_json(data: Mapping[str, Any]) -> Work:
    """The other direction."""
    prompt = Text(data["customer"], split(data["prompt"]), data["public"])
    for word in data["said"]:
        prompt.add(word)
    prompt.names(len(prompt.words) // BLOCK)  # hashed here, where nobody waits for it
    return Work(data["id"], data["customer"], prompt, data["largest"], data["kind"], len(data["said"]), data["smaller"], data["seen"])


def end_from_json(data: Mapping[str, Any]) -> End:
    """The end of an answer, or what is known before it. A field that this version does not know is left out: while a new
    version is rolled out, the other side may be a step ahead."""
    return End(**{key: value for key, value in data.items() if key in End.__dataclass_fields__})


def check_signed(keys: Keys, name: str, request: Request, now: float) -> str:
    """The stamp of a call to the service ``name``, if the call is signed as it should be."""
    return check_call(keys.hop, name, request.path, request.body, request.headers.get("x-signature"), now, request.method)


class _Lines:
    """Tells another service what happens to its work: one line of JSON for each word, and one for the end. An empty line
    between them says nothing but "still here", see :mod:`serving.live`."""

    def __init__(self, respond: Respond, cuts: bool) -> None:
        """``cuts``: a lost request has no end, because whoever would write it is dead."""
        self._stream = Stream("application/x-ndjson")
        self._cuts = cuts
        self.about: Callable[[], End] | None = None  #: what is known about the work now
        self._told = ""
        respond(Response(200, self._stream))

    def words(self, number: int, words: Sequence[str]) -> None:
        line: dict[str, Any] = {"n": number, "words": list(words)}
        known = self.about() if self.about is not None else None
        if known is not None and known.server != self._told:
            # Once for each server that works on it. Whoever hangs up hears nothing more, and has to know it before.
            self._told, line["about"] = known.server, asdict(known)
        self._stream.push(json.dumps(line).encode() + b"\n")

    def ended(self, end: End) -> None:
        if self._cuts and end.finish == "lost":
            self._stream.close("cut")
            return
        self._stream.push(json.dumps({"end": asdict(end)}).encode() + b"\n")
        self._stream.close()


class RouterDoor(Door):
    """``POST /ask`` for the gateway."""

    name = "router"

    def __init__(self, router: Router, keys: Keys) -> None:
        """Work for ``router``."""
        self._router, self._keys, self._once = router, keys, Once()

    def _read(self, request: Request) -> Any:
        stamp = check_signed(self._keys, self.name, request, self._router.loop.now)
        return stamp, work_from_json(json.loads(request.body)) if request.path == "/ask" else None

    @answer_problems
    def handle(self, request: Request, respond: Respond) -> Hangup:
        """Take one piece of work."""
        stamp, work = self._ready(request)
        self._once.check(stamp, self._router.loop.now)
        if work is None:
            raise Problem(404, "no_such_page")
        lines = _Lines(respond, cuts=False)
        call = self._router.send(work, lines)
        lines.about = call.about
        return call


class ModelDoor(Door):
    """``POST /write`` and ``POST /report`` for the router."""

    def __init__(self, server: ModelServer, keys: Keys) -> None:
        """Work for ``server``."""
        self._server, self._keys, self._once = server, keys, Once()

    def _read(self, request: Request) -> Any:
        stamp = check_signed(self._keys, self._server.name, request, self._server.loop.now)
        return stamp, work_from_json(json.loads(request.body)) if request.path == "/write" else None

    @answer_problems
    def handle(self, request: Request, respond: Respond) -> Hangup | None:
        """Take one piece of work, or say how things are."""
        server = self._server
        stamp, work = self._ready(request)
        self._once.check(stamp, server.loop.now)
        if request.path == "/report":
            respond(Response(200, {**asdict(server.report(copy=True)), "blocks": sorted(server.memory.blocks)}))
            return None
        if work is None:
            raise Problem(404, "no_such_page")
        run = server.submit(work, _Lines(respond, cuts=True))
        return lambda: server.cancel(run)
