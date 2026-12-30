"""Shared by the tests: a listener that keeps everything, small servers, and a server that a test controls.

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

from serving.engine import ModelServer, Report
from serving.loop import Loop
from serving.prompts import Drawn, Text
from serving.router import Router
from serving.settings import LARGE, Batching, Limits, Routing, Scaling, Settings
from serving.system import System
from serving.work import End, Work

#: Numbers that a test can count on its fingers: a step takes 100 ms, plus 1 ms for a token and 10 ms for a word.
PLAIN = replace(LARGE, name="plain", fixed=0.1, per_read=0.001, per_word=0.01, memory=1_000)
#: Reads everything at once and keeps nothing free.
WHOLE = Batching(step=None, keep_free=0.0)
#: No limits for customers and no autoscaler.
STILL = Settings(limits=Limits(tokens=None, running=None), scaling=Scaling(signal=None), servers=2)


class Heard:
    """A listener. ``said`` are the words, ``at`` the times of the messages, ``ends`` what should be one end."""

    def __init__(self, loop=None):
        self.loop, self.said, self.numbers, self.at, self.ends = loop, [], [], [], []

    def words(self, number, words):
        self.said.extend(words)
        self.numbers.append(number)
        self.at.append(self.loop.now if self.loop else None)

    def ended(self, end):
        self.ends.append(end)
        self.ended_at = self.loop.now if self.loop else None

    @property
    def end(self):
        assert len(self.ends) == 1, f"{len(self.ends)} ends"
        return self.ends[0]


def drawn(prompt=100, words=10, own="x", largest=100, kind="chat", customer="mia", **more):
    """A piece of work without words."""
    return Work(str(own), customer, Drawn(prompt, words, own, **more), largest, kind)


def text(question, customer="mia", largest=100, kind="chat", public=0, **more):
    """A piece of work with words."""
    return Work("", customer, Text(customer, question.split(), public), largest, kind, **more)


def undisturbed(question, words, customer="mia"):
    """What the model says if nobody disturbs it."""
    said = Text(customer, question.split())
    return [said.write() for _ in range(words)]


def lone(batching=WHOLE, model=PLAIN, **more):
    """A server on a loop of its own."""
    loop = Loop()
    return loop, ModelServer(loop, "alone", model, batching, **more)


def send(loop, server, work):
    """Submit, and listen."""
    heard = Heard(loop)
    heard.run = server.submit(work, heard)
    return heard


class Scripted:
    """The way to a server that answers when the test says so."""

    def __init__(self, report=None):
        self.sent, self.hung_up, self.report, self.asked = [], [], report or Report(0.0, free=60_000, limit=60_000), 0

    def send(self, work, listener):
        self.sent.append((work, listener))
        return lambda: self.hung_up.append(work.id)

    def ask(self, done):
        self.asked += 1
        done(self.report)

    def look(self):
        return self.report

    def word(self, n=0, number=1, words=()):
        """The first word of the ``n``-th request that it got, or the word with this number."""
        self.sent[n][1].words(number, words)

    def end(self, n=0, finish="stop", **more):
        self.sent[n][1].ended(End(finish, **more))


def scripted_router(servers=2, small=0, **routing):
    """A router in front of scripted servers ``s1``, ``s2``, ... and ``t1``, ... with the smaller model."""
    loop = Loop()
    router = Router(loop, "large-1", Routing(**routing), "small-1")
    ways = {}
    for n in range(servers):
        ways[f"s{n + 1}"] = Scripted()
        router.add(f"s{n + 1}", ways[f"s{n + 1}"], LARGE)
    for n in range(small):
        ways[f"t{n + 1}"] = Scripted()
        router.add(f"t{n + 1}", ways[f"t{n + 1}"], replace(LARGE, name="small-1"))
    return loop, router, ways


def system(**changes):
    """The whole system without limits or autoscaler, unless the test changes that."""
    return System(replace(STILL, **changes))


def ask(s, work):
    """One request through the gateway of a :class:`~serving.system.System`."""
    heard = Heard(s.loop)
    heard.hang_up = s.gateway.open(work.customer, work, heard)
    return heard
