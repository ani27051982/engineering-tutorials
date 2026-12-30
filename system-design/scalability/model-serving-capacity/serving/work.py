"""What travels between the services: a piece of work on the way in, words and one end on the way out.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass
from typing import Protocol

from serving.prompts import Prompt

#: Ends that are answers. "stop": the model had said everything. "length": it was cut at the largest answer allowed.
ANSWERED = ("stop", "length")


@dataclass
class Work:
    """One request. ``prompt`` also holds the words that another server has already written."""

    id: str
    customer: str
    prompt: Prompt
    largest: int  #: words that the answer may have
    kind: str = "chat"  #: or "job": nobody waits in front of a screen
    written: int = 0  #: words of the answer that are in ``prompt`` already
    smaller: bool = True  #: a chat may be answered by the smaller model if the other one has no room
    seen: int = 0  #: tokens of prompt and answer that another server had read or written, as far as anybody knows

    @property
    def asked(self) -> int:
        """Tokens of the prompt itself."""
        return self.prompt.asked

    @property
    def room(self) -> int:
        """Tokens that it can need at most."""
        return self.prompt.asked + self.largest


@dataclass
class End:
    """How a request has ended. Every request gets exactly one."""

    finish: str
    written: int = 0  #: words of the whole answer
    read: int = 0  #: prompt tokens that were read, again or for the first time
    again: int = 0  #: of these, tokens that had been read or written before
    cached: int = 0  #: prompt tokens that need not be read at its first server, because they lay in the memory
    put_back: int = 0  #: how often it had to leave a batch
    pause: float = 0.0  #: the longest time between two of its words, in seconds
    moves: int = 0  #: how often it went on at another server
    model: str = ""
    server: str = ""
    seen: int = 0  #: tokens of prompt and answer that had been read or written when it ended; 0 if nobody can say

    @property
    def answered(self) -> bool:
        """Whether this is an answer, complete or cut at the length that was allowed."""
        return self.finish in ANSWERED


class Listener(Protocol):
    """Who has sent a piece of work."""

    def words(self, number: int, words: Sequence[str]) -> None:
        """``number`` words of the answer are there. For a :class:`~serving.prompts.Text` this comes with every word;
        for a drawn prompt only once, with the first one."""

    def ended(self, end: End) -> None:
        """It is over. Nothing comes after this."""


class Client(Protocol):
    """The way to somebody who does work: a server, or the router."""

    def send(self, work: Work, listener: Listener) -> Hangup:
        """Send it. The result hangs up: nothing more is heard, and the other side stops at the next step."""


class Hangup(Protocol):
    """Give up a request. The answer is what this side knows about it, or None."""

    def __call__(self) -> End | None: ...
