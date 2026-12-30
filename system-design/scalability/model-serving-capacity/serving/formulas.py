"""Capacity on paper: what one server can do, and how many are needed.

Take ``F`` for the fixed part of a step, ``R`` for each prompt token read, ``W`` for each word, ``P`` for the prompt
tokens that have to be read, ``A`` for the words of the answer, and ``x`` for the requests a second at one server.

* one request alone: first word after ``F + R P + W``, every other word after ``F + W``;
* a request is ``R P + W A`` seconds of work, so ``u = x (R P + W A)`` is the share of the time that is work. What is
  left is for the fixed parts, one for each step: ``step = F / (1 - u)``. That is the time between two words;
* everybody who writes needs ``A`` steps, so ``n = x A step`` answers are in the batch;
* each of them holds its prompt and what it has written so far. Long answers are in the batch for longer, so the
  average over the batch is not the average over the requests: ``m = E[P A + A^2 / 2] / E[A]`` tokens.

A promise about the time between two words gives the highest ``x``, the memory gives another one, and the lower one
counts. These are averages. They say nothing about a bad minute, and example 11 measures how much that is.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from collections.abc import Sequence
from dataclasses import dataclass

from serving.settings import Model


def step(model: Model, read: float, words: float) -> float:
    """Seconds for one step."""
    return model.fixed + model.per_read * read + model.per_word * words


def alone(model: Model, prompt: int, written: int, piece: int | None = None, cached: int = 0) -> tuple[float, float]:
    """Seconds until the first and until the last word of a request that has the server for itself."""
    new = prompt - cached
    steps = math.ceil(new / piece) if piece else 1
    first = steps * model.fixed + model.per_read * new + model.per_word
    return first, first + (written - 1) * step(model, 0, 1)


def words_per_second(model: Model, batch: int) -> float:
    """What a full batch writes while nobody reads."""
    return batch / step(model, 0, batch)


@dataclass(frozen=True)
class Mix:
    """What the average request is like, and what the average place in a batch holds."""

    read: float  #: prompt tokens that have to be read
    written: float
    held: float  #: tokens in memory for one place in the batch, on average over time

    @classmethod
    def of(cls, requests: Sequence[tuple[int, int, int]]) -> Mix:
        """From many requests: prompt, tokens of it that are cached, words of the answer."""
        n = len(requests)
        written = sum(a for _, _, a in requests)
        return cls(sum(p - c for p, c, _ in requests) / n, written / n,
                   sum(p * a + a * a / 2 for p, _, a in requests) / written)

    @classmethod
    def naive(cls, requests: Sequence[tuple[int, int, int]]) -> Mix:
        """The same with averages only: average prompt plus half of the average answer."""
        n = len(requests)
        written = sum(a for _, _, a in requests) / n
        return cls(sum(p - c for p, c, _ in requests) / n, written, sum(p for p, _, _ in requests) / n + written / 2)


@dataclass(frozen=True)
class Load:
    """One server at a certain rate."""

    rate: float
    work: float  #: share of the time that is not the fixed part of a step
    step: float  #: seconds between two words
    batch: float  #: answers in the batch
    memory: float  #: tokens held


def at_rate(model: Model, mix: Mix, rate: float) -> Load | None:
    """How a server does at ``rate`` requests a second. None if it cannot."""
    work = rate * (model.per_read * mix.read + model.per_word * mix.written)
    if work >= 1:
        return None
    each = model.fixed / (1 - work)
    batch = rate * mix.written * each
    return Load(rate, work, each, batch, batch * mix.held)


@dataclass(frozen=True)
class Capacity:
    """Requests a second that one server can take."""

    by_words: float  #: until the time between two words is what was promised
    by_memory: float  #: until the memory is full
    by_batch: float  #: until the batch is full

    @property
    def rate(self) -> float:
        """The lowest one counts."""
        return min(self.by_words, self.by_memory, self.by_batch)


def capacity(model: Model, mix: Mix, promise: float, most: int, memory_share: float = 1.0) -> Capacity:
    """``promise`` is the longest time between two words; ``memory_share`` the part of the memory that may be planned."""
    work = model.per_read * mix.read + model.per_word * mix.written

    def until(batch: float) -> float:
        # batch = x A F / (1 - x work), solved for x
        return batch / (mix.written * model.fixed + batch * work)

    return Capacity(max(0.0, 1 - model.fixed / promise) / work, until(memory_share * model.memory / mix.held), until(most))


def servers(rate: float, one: float, target: float = 1.0, spare: int = 0) -> int:
    """Servers for ``rate`` requests a second if each is filled to ``target`` of what it can, and ``spare`` more."""
    return math.ceil(rate / (one * target) - 1e-9) + spare


def spare(growth: float, start: float, one: float, losses: int = 1) -> int:
    """Servers to keep ready: for what the load grows (requests a second, each second) while a new one starts, and for
    ``losses`` that may die at the worst moment."""
    return math.ceil(growth * start / one - 1e-9) + losses


def percentile(values: Sequence[float], share: float) -> float:
    """The smallest value that this share of all values does not exceed. ``values`` need not be in order."""
    ordered = sorted(values)
    return ordered[max(0, math.ceil(share * len(ordered) - 1e-9) - 1)]
