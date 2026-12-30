"""Shared by the integration tests: the whole system on real ports whose clock the test moves, and people who use HTTP.

No test here depends on how fast something runs. The clock stands still until every message has been read, each word of
each answer included. Real time is only spent on waiting for a state, with a limit that a sound program never reaches.

Author: Animesh Kumar Dubey
"""

import itertools
import json
import threading
import time
from dataclasses import replace

import pytest

from serving import live
from serving.client import call, listen
from serving.keys import Keys, make_login
from serving.live import LiveSystem
from serving.prompts import Text
from serving.settings import LARGE, SMALL, Batching, Limits, Routing, Scaling, Settings

#: In real seconds, and only a broken test ever waits so long.
LIMIT = 30
#: A step takes 100 ms, plus 1 ms for a token and 10 ms for a word. That is few steps, and so few messages, a second.
SLOW = replace(LARGE, fixed=0.1, per_read=0.001, per_word=0.01, memory=3_000, machine=2.0, weights=4.0, warm_up=2.0)
CALM = Settings(model=SLOW, small=replace(SMALL, fixed=0.05, per_read=0.0002, per_word=0.002, memory=6_000), servers=2, largest=500,
                batching=Batching(step=0.5, keep_free=0.0), limits=Limits(tokens=None, running=None), routing=Routing(age=1.0),
                scaling=Scaling(signal=None, least=2, most=5, every=1.0, calm=30.0, target=4.0, spare=0))


def wait_for(condition):
    """Wait for a state, never for a time."""
    deadline = time.monotonic() + LIMIT
    while not condition():
        assert time.monotonic() < deadline, "it never happened"
        time.sleep(0.005)


class Person(threading.Thread):
    """Somebody who asks over HTTP, on a thread, and reads word by word. The clock waits for them."""

    count = 0

    def __init__(self, stage, body, name="mia", kind="chat", leaves_after=None, **headers):
        super().__init__(daemon=True)
        Person.count += 1
        self.body = body if isinstance(body, dict) else {"prompt": body}
        self.name_, self.kind, self.leaves_after = name, kind, leaves_after
        self.number = f"client-{Person.count}"
        self.loop, self.port = stage.loop, stage.system.front.port
        self.login = stage.login(name, kind)
        self.headers = {**headers, "X-Call": self.number}
        self.came = stage.now
        self.at = []  # when each word came, by the clock of the test
        self.answer = None
        self.loop.sent(self.number)
        self.start()

    def run(self):
        self.answer = listen(self.port, self.login, self.body, self._heard, **self.headers)
        self.loop.finished(self.number)

    def _heard(self, answer):
        with self.loop.lock:
            self.at.append(self.loop.now)
        if self.leaves_after == len(answer.words):
            self.loop.left(self.number)
            return False
        self.loop.received(self.number)
        return True

    def result(self):
        self.join(LIMIT)
        assert self.answer is not None, "no answer"
        return self.answer

    def expected(self):
        """What the model says to this prompt if nobody disturbs it, as far as this answer goes."""
        text = Text(self.name_, self.body["prompt"].split())
        return [text.write() for _ in self.result().words]

    def check(self):
        """Whatever has happened: every word once, in order, and the right one."""
        answer = self.result()
        assert answer.numbers == list(range(1, len(answer.words) + 1)) and answer.words == self.expected()
        return answer


class Stage:
    """The system, its operators, and time."""

    def __init__(self, settings=CALM, **more):
        self.keys = Keys.from_env({})
        more.setdefault("ids", map("r-{:06d}".format, itertools.count(1)).__next__)
        self.system = LiveSystem(settings, self.keys, lab=True, **more)
        self.loop = self.system.loop
        self.people = []

    @property
    def now(self):
        return self.system.now()

    def login(self, name="mia", kind="chat"):
        return make_login(self.keys.login, name, self.now, 1e6, kind=kind)

    def person(self, body, *args, **more):
        self.people.append(Person(self, body, *args, **more))
        return self.people[-1]

    def go(self, seconds):
        self.loop.advance(seconds)

    def until(self, condition, seconds=60.0, step=0.05):
        """Move the clock until something is true."""
        end = self.now + seconds
        while not condition():
            assert self.now < end, "it did not happen in time"
            self.go(step)

    def ask(self, method, path, login="", body=None, **headers):
        """One request that is answered without time passing."""
        return call(self.system.front.port, method, path, login, body, **headers)

    def admin(self, method, path, body=None, role="operator"):
        login = make_login(self.keys.admin, role, 0.0, 1e7, role=role)
        status, _, answer = call(self.system.back.port, method, f"/admin/{path}", login, body)
        return status, answer

    def server(self, name="large-1-1"):
        return self.system.fleet.members[name].server

    def busy(self):
        """The name of the server with the most requests."""
        with self.loop.lock:
            return max(self.system.router.entries.values(), key=lambda e: len(e.trips)).name

    def at_rest(self):
        """Nothing runs, nothing is held, nothing is reserved, and every request is in the log exactly once."""
        s = self.system
        with self.loop.lock:
            assert s.gateway.inside == 0 and not s.router._trips and not s.router.line._accounts
            for server in s.fleet.servers():
                assert not server.batch and server.memory.held == 0 and server.memory.peak <= server.memory.limit
            assert not any(a.running for a in s.gateway.limiter._accounts.values())
            ids = [line.id for line in s.usage.store.lines]
            assert len(ids) == len(set(ids)) == s.gateway.count["asked"] - len(s.usage.waiting)


@pytest.fixture
def stage(monkeypatch):
    """Factory for stages. Afterwards every door is closed and no thread is left.

    The clock stands still for as long as the machine needs. So nobody may lose patience in real time here, and nobody says
    "still here", unless a test wants to see just that."""
    monkeypatch.setattr(live, "HEARTBEAT", 1e9)
    monkeypatch.setattr(live, "REPORT_PATIENCE", LIMIT)
    before = set(threading.enumerate())
    stages = []

    def build(*args, **more):
        stages.append(Stage(*args, **more))
        return stages[-1]

    yield build
    for one in stages:
        one.system.close()
    wait_for(lambda: not [t for t in threading.enumerate() if t not in before and t.is_alive()])


def words_of(text):
    """The JSON lines of a log."""
    return [json.loads(line) for line in text.splitlines() if line.startswith("{")]
