"""Invented customers and what they ask for. Every choice comes from a seeded generator.

Lengths follow a log-normal distribution: most are short and a few are very long, as with real prompts and answers.
The numbers (medians, spread, how much of a prompt is shared) are chosen, not measured on anybody's traffic.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import random
from collections.abc import Callable, Iterator
from dataclasses import dataclass
from typing import Any

from serving.prompts import Drawn
from serving.settings import BLOCK
from serving.work import Work


@dataclass(frozen=True)
class Length:
    """A log-normal length with this mean. ``spread`` 0 makes all alike; with 1 the median is 0.61 of the mean."""

    mean: float
    spread: float = 0.8
    most: int = 20_000

    def draw(self, rng: random.Random) -> int:
        """One length, at least 1."""
        if not self.spread:
            return round(self.mean)
        middle = math.log(self.mean) - self.spread**2 / 2
        return max(1, min(self.most, round(rng.lognormvariate(middle, self.spread))))

    def average(self) -> float:
        """The mean of what is drawn. It is below ``mean``, because nothing is longer than ``most``."""
        if not self.spread:
            return min(self.mean, self.most)
        edge = (math.log(self.most / self.mean) + self.spread**2 / 2) / self.spread
        return self.mean * _below(edge - self.spread) + self.most * (1 - _below(edge))

    @classmethod
    def with_average(cls, average: float, spread: float, most: int) -> Length:
        """The length that has this average after the cut at ``most``."""
        low, high = average, 10 * average
        while high - low > 1e-6 * average:
            guess = (low + high) / 2
            low, high = (guess, high) if cls(guess, spread, most).average() < average else (low, guess)
        return cls(high, spread, most)


def _below(x: float) -> float:
    """The share of a normal distribution that is below ``x``."""
    return (1 + math.erf(x / math.sqrt(2))) / 2


@dataclass(frozen=True)
class Kind:
    """One sort of request."""

    name: str
    question: Length  #: new tokens in each prompt
    answer: Length
    customers: int = 1
    beginning: int = 0  #: tokens of instructions that all prompts of one customer begin with
    popular: float = 0.0  #: above 0, a few customers send most requests; 1 is strong
    again: float = 0.0  #: share of the requests that go on with an earlier conversation
    kind: str = "chat"
    largest: int = 2_000


#: The everyday chat of this lesson: 1,000 tokens of prompt on average, 250 words of answer.
CHAT = Kind("chat", Length(1_000), Length(250, most=2_000), customers=200)
#: Work for the night: longer, and nobody waits in front of a screen.
JOB = Kind("job", Length(3_000), Length(400, most=2_000), customers=10, kind="job")


@dataclass
class _Talk:
    customer: str
    own: Any
    tokens: int
    free: float  # when the customer has read the answer and may ask again


class Source:
    """Makes requests of one kind."""

    def __init__(self, kind: Kind, seed: int, longer: Callable[[float], float] = lambda now: 1.0) -> None:
        """The same seed gives the same requests. ``longer`` says how much longer the answers are at a certain time."""
        self.kind, self.rng, self._longer = kind, random.Random(f"{kind.name} {seed}"), longer
        self._number = 0
        self._talks: list[_Talk] = []
        weights = [1 / (n + 1) ** kind.popular for n in range(kind.customers)]
        total, self._shares = 0.0, []
        for w in weights:
            total += w / sum(weights)
            self._shares.append(total)

    def _customer(self) -> int:
        at = self.rng.random()
        return next((n for n, edge in enumerate(self._shares) if at < edge), 0)

    def draw(self, now: float) -> Work:
        """The next request."""
        kind, rng = self.kind, self.rng
        self._number += 1
        length = max(1, min(kind.answer.most, round(kind.answer.draw(rng) * self._longer(now))))
        talk = None
        if kind.again and rng.random() < kind.again:
            # The one who has waited longest. It asks its next question below everything that was said so far.
            talk = next((t for t in self._talks if t.free <= now), None)
        if talk is None:
            customer = f"{kind.name}-{self._customer()}"
            talk = _Talk(customer, (kind.name, self._number), kind.beginning, 0.0)
        else:
            self._talks.remove(talk)
        talk.tokens += kind.question.draw(rng)
        prompt = Drawn(talk.tokens, length, talk.own, talk.customer, kind.beginning // BLOCK)
        written = min(length, kind.largest)
        if kind.again and talk.tokens + written < 12_000:
            talk.tokens += written
            talk.free = now + 20 + 0.1 * written + rng.expovariate(1 / 20)
            self._talks.append(talk)
            del self._talks[:-2_000]
        return Work("", talk.customer, prompt, kind.largest, kind.kind)


def arrivals(source: Source, rate: Callable[[float], float], highest: float, end: float, begin: float = 0.0) -> Iterator[tuple[float, Work]]:
    """Requests at random times, ``rate(t)`` a second at time t, which is never above ``highest``."""
    rng, now = random.Random(source.rng.random()), begin
    while True:
        now += rng.expovariate(highest)
        if now >= end:
            return
        if rng.random() * highest < rate(now):
            yield now, source.draw(now)


def steady(kind: Kind, rate: float, end: float, seed: int, begin: float = 0.0) -> Iterator[tuple[float, Work]]:
    """The same rate all the time."""
    return arrivals(Source(kind, seed), lambda now: rate, rate, end, begin)


def settled(kind: Kind, rate: float, end: float, seed: int, before: float = 1_800.0) -> Iterator[tuple[float, Work]]:
    """The same, for people who have been talking for a while already. A conversation gets longer with every question,
    and a crowd that has just begun has only short ones. So ``before`` seconds of questions are drawn and not sent."""
    return ((at, work) for at, work in steady(kind, rate, end, seed, begin=-before) if at >= 0)
