"""Every number and every switch in one place. All of them are inputs: round, plausible, and measured on no real machine.

Put your own numbers here (your model's step times, your memory, your prices) and run the examples again.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field, replace
from typing import Any, TypeVar

#: Tokens in one block of prompt memory. Whole blocks can be shared by several requests; a part of one cannot.
BLOCK = 100
#: The unit of money is the dollar and the unit of time the second, everywhere.
MINUTE, HOUR = 60.0, 3600.0

T = TypeVar("T")


def but(settings: T, **changes: Any) -> T:
    """A copy with some fields changed."""
    return replace(settings, **changes)  # type: ignore[type-var]


@dataclass(frozen=True)
class Model:
    """One model on one server. A step takes ``fixed + per_read * tokens read + per_word * words written`` seconds."""

    name: str = "large-1"
    fixed: float = 0.020  #: a step takes this long, whatever is in it
    per_read: float = 0.0002  #: for each prompt token that the step reads: 5,000 a second
    per_word: float = 0.001  #: for each word that the step writes, one for every answer in the batch
    memory: int = 60_000  #: tokens that fit into the prompt memory
    price: float = 4.0  #: dollars an hour
    machine: float = 60.0  #: a new server: to get a machine,
    weights: float = 150.0  #: to load the weights,
    warm_up: float = 30.0  #: and to get warm

    @property
    def start(self) -> float:
        """Seconds from the order of a server to its first request."""
        return self.machine + self.weights + self.warm_up


LARGE = Model()
#: Quicker, cheaper, sooner there, and not as good. How much worse its answers are, this lesson cannot say.
SMALL = Model("small-1", fixed=0.008, per_read=0.00004, per_word=0.0002, memory=120_000, price=1.0, machine=30.0,
              weights=20.0, warm_up=10.0)


@dataclass(frozen=True)
class Batching:
    """How one server fills its batch and its memory."""

    mode: str = "running"  #: "one" at a time, "fixed" batches, or a "running" batch that anybody may join at any step
    most: int = 48  #: answers in the batch
    piece: int | None = None  #: prompt tokens that one step reads at most; None sets no such limit
    #: A step reads what fits into this time beside a word for each who writes and one first word. None sets no such limit. It
    #: can last longer: every further prompt that it reads to the end adds its own first word, up to 47 ms with 48 in the batch.
    #: And it reads at least one block, however little time is left.
    step: float | None = 0.100
    order: str = "shared"  #: whose prompt is read: the "first" who came, the "shortest", or half of the piece each
    full: str = "put back"  #: how memory is given: "refuse" or "wait" (room for the largest answer first), or "put back"
    keep_free: float = 0.1  #: only for "put back": who joins must leave this share of the memory free
    share: bool = True  #: keep blocks of prompts for the next request that begins the same way
    give_way: bool = True  #: a chat that finds no room puts a batch job back
    job_turn: int = 10  #: if jobs wait, every tenth place goes to one of them
    job_waits: float = 600.0  #: a job whose turn it is may be too large just now. Chats pass it for so many seconds


@dataclass(frozen=True)
class Routing:
    """How the router chooses a server, and what it does when there is none."""

    rule: str = "score"  #: "in turn", "shortest" or "score"
    queue_weight: float = 1.0
    memory_weight: float = 1.0
    beginning_weight: float = 2.0
    unread: int | None = 4  #: a server that owes this many first words to chats gets no more of them
    unread_jobs: int = 1  #: jobs have places of their own at each server, or they would sit on those of the chats
    long: int = 4_000  #: a prompt with more new tokens than this is long, and
    longs: int | None = 1  #: a server that still has to read so many long ones gets no other long one
    inside: int = 256  #: a server with so many requests gets no more
    age: float = 0.0  #: seconds between two reports of a server; 0 means that the router always knows
    count_own: bool = True  #: correct an old report by what this router has sent since
    fair: bool = True  #: the next one is of the customer who has had the least; otherwise first come, first served
    chat_first: bool = True
    job_turn: int = 10  #: if jobs wait, every tenth place goes to one of them
    moves: int = 2  #: how often a request may go on at another server
    rereads: int | None = None  #: moved requests that one server reads at a time; None sets no such limit
    patience: float = 5.0  #: a chat stands in line this long, and is then told that everybody is busy
    move_patience: float = 30.0  #: a request that a server has lost waits this long for the next one
    job_patience: float = 4 * HOUR
    #: After so many seconds a chat that stands in line is given to the smaller model. One that a server has already taken
    #: stays there, even if its first word needs longer.
    smaller_after: float | None = None
    failures: int = 3  #: the breaker of a server opens after so many failures in a row
    pause: float = 10.0  #: and lets one request look after so many seconds


@dataclass(frozen=True)
class Limits:
    """What one customer may ask for. None switches a limit off."""

    requests: int | None = None  #: a minute
    tokens: int | None = 200_000  #: a minute, prompt and answer
    charge: str = "largest"  #: what is taken at the door: "largest" answer allowed, a "guess", or nothing ("after")
    guess: int = 0  #: words, for "guess"
    running: int | None = 50  #: requests at a time


@dataclass(frozen=True)
class Promise:
    """What a chat is promised. An answer that keeps both is a useful one."""

    first: float = 2.0  #: seconds until the first word
    word: float = 0.100  #: seconds between two words, on average over the answer
    job: float = HOUR  #: a batch job is useful if it is done in this time


@dataclass(frozen=True)
class Scaling:
    """When to add and when to remove servers."""

    signal: str | None = "inside"  #: see :mod:`serving.autoscaler`; None never changes anything
    target: float = 18.0  #: what one server should have of that signal
    window: float = 300.0  #: only for the signal "first": the first words of so many seconds are looked at
    spare: int = 1  #: servers above what the signal asks for
    least: int = 2
    most: int = 12
    every: float = 15.0  #: seconds between two looks
    calm: float = 300.0  #: a server goes only if none was needed for this long
    drain: bool = True  #: a server that goes finishes its answers first
    drain_most: float = 600.0  #: and has this long for it


@dataclass(frozen=True)
class Settings:
    """The whole system."""

    model: Model = LARGE
    small: Model = SMALL
    batching: Batching = field(default_factory=Batching)
    routing: Routing = field(default_factory=Routing)
    limits: Limits = field(default_factory=Limits)
    promise: Promise = field(default_factory=Promise)
    scaling: Scaling = field(default_factory=Scaling)
    servers: int = 4  #: that are up at the start
    small_servers: int = 0
    largest: int = 2_000  #: words of an answer that nobody has limited, and the most that may be asked for
    deadline: float = 600.0  #: seconds after which the gateway ends any chat


USUAL = Settings()
