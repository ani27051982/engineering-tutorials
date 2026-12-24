"""Shared by the tests: a scripted system, and a loop that moves the fake clock.

Author: Animesh Kumar Dubey
"""

from cachecheck import Answer, CheckerConfig, ConsistencyChecker, Event, FakeClock, Row, StreamGap, Unreachable
from cachecheck.model import digest_of


class ScriptedSystem:
    """A :class:`~cachecheck.SystemClient` whose every answer the test writes down."""

    def __init__(self, replicas=("r1",)):
        self.names = list(replicas)
        self.events = []
        self.first_offset = 0
        self.answers = {}  # replica -> Answer, or None for no answer
        self.rows = {}  # key -> Row, or None for no answer
        self.records = []  # trace records, or None for no answer
        self.gets = []  # (replica, key, offset) of every cache read

    def write(self, key, version, value, at):
        event = Event(self.first_offset + len(self.events), key, version, digest_of(value), at)
        self.events.append(event)
        self.rows[key] = Row(version, value)
        return event

    def replicas(self):
        if self.names is None:
            raise Unreachable("discovery")
        return list(self.names)

    def get(self, replica, key, offset):
        self.gets.append((replica, key, offset))
        answer = self.answers[replica]
        if answer is None:
            raise Unreachable(replica)
        return answer

    def read_stream(self, offset, limit):
        if self.events is None:
            raise Unreachable("stream")
        if offset < self.first_offset:
            raise StreamGap(self.first_offset)
        return self.events[offset - self.first_offset:][:limit]

    def read_database(self, key):
        row = self.rows[key]
        if row is None:
            raise Unreachable("database")
        return row

    def trace(self, key):
        if self.records is None:
            raise Unreachable("trace store")
        return self.records


OLD = Answer("hit", 3, digest_of("old"), True)
NEW = Answer("hit", 4, digest_of("new"), True)
MISS = Answer("miss", None, None, True)
NOT_FOUND = Answer("not_found", None, None, True)


def scripted(answer, replicas=("r1",), **config):
    """A checker over one write of version 4 at time 0, with ``answer`` from every replica."""
    system = ScriptedSystem(replicas)
    system.answers = {name: answer for name in replicas}
    system.write("x", 4, "new", 0)
    clock = FakeClock(0)
    return system, clock, ConsistencyChecker(system, clock, CheckerConfig(**config))


def run(checker, clock, until_s, step_s=1, heartbeat=None):
    """Tick every ``step_s`` seconds up to ``until_s``; ``heartbeat`` is called before each tick."""
    while clock.now_ms() < until_s * 1000:
        clock.advance(step_s * 1000)
        if heartbeat is not None:
            heartbeat()
        checker.tick()


def by_age(checker, result):
    """How many samples ended as ``result`` at each reporting age, since the start."""
    return [sum(n for (age, _, r), n in checker.totals.items() if (age, r) == (a, result))
            for a in checker.config.report_ages_ms]
