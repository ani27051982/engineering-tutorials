"""Random histories: requests, customers who leave, dead servers, slow servers, servers that come and go.

Every history is drawn from its seed, rules of the servers and the router included, and runs on the clock of a
simulation. After every single moment the books of all parts are added up again from outside. At the end nothing may
be left. The last tests break the program on purpose, to show that these checks would see it.

Author: Animesh Kumar Dubey
"""

import random
from collections import Counter, defaultdict
from dataclasses import replace
from functools import lru_cache

import pytest

from serving.engine import ModelServer
from serving.gateway import _Visit
from serving.limits import Limiter
from serving.memory import Memory
from serving.prompts import Drawn, Text
from serving.router import Router
from serving.settings import BLOCK, LARGE, SMALL, Batching, Limits, Routing, Scaling, Settings
from serving.system import System
from serving.usage import UsageLog
from serving.work import Work
from tests.helpers import Heard, undisturbed

pytestmark = pytest.mark.integration

PEOPLE = ("mia", "noor", "omar")
#: Small and quick to fill; a new server is there after eight seconds.
MODEL = replace(LARGE, memory=2_500, fixed=0.02, per_read=0.0005, per_word=0.002, machine=2.0, weights=4.0, warm_up=2.0)
LITTLE = replace(SMALL, memory=4_000, machine=1.0, weights=1.0, warm_up=1.0)


def any_settings(rng):
    """Rules that nobody would choose together, too."""
    pick = rng.choice
    batching = Batching(
        mode=pick(("running", "running", "running", "fixed", "one")),
        most=pick((3, 12, 48)),
        piece=pick((None, 100, 500)),
        step=pick((None, 0.1, 0.3)),
        order=pick(("shared", "first", "shortest")),
        full=pick(("put back", "put back", "wait", "refuse")),
        keep_free=pick((0.0, 0.1, 0.3)),
        share=rng.random() < 0.8,
        give_way=rng.random() < 0.7,
        job_turn=pick((2, 10)),
    )
    routing = Routing(
        rule=pick(("score", "score", "in turn", "shortest")),
        unread=pick((None, 1, 4)),
        long=600,
        longs=pick((None, 1, 2)),
        inside=pick((6, 256)),
        age=pick((0.0, 0.0, 0.3, 2.0)),
        count_own=rng.random() < 0.7,
        fair=rng.random() < 0.7,
        chat_first=rng.random() < 0.8,
        job_turn=pick((2, 10)),
        moves=pick((0, 1, 2, 5)),
        rereads=pick((None, 1)),
        patience=pick((2.0, 20.0)),
        move_patience=pick((5.0, 60.0)),
        job_patience=600.0,
        smaller_after=pick((None, 0.5)),
        pause=pick((1.0, 10.0)),
    )
    limits = Limits(
        requests=pick((None, None, 6)),
        tokens=pick((None, 6_000, 60_000)),
        charge=pick(("largest", "guess", "after")),
        guess=60,
        running=pick((None, 4, 20)),
    )
    scaling = Scaling(
        signal=pick((None, "inside", "queue", "memory", "first", "busy", "rate")),
        target=pick((0.5, 4.0)),
        spare=pick((0, 1)),
        least=1,
        most=4,
        every=1.0,
        calm=5.0,
        drain=rng.random() < 0.7,
        drain_most=pick((2.0, 60.0)),
    )
    return Settings(
        model=MODEL,
        small=LITTLE,
        batching=batching,
        routing=routing,
        limits=limits,
        scaling=scaling,
        servers=rng.randint(1, 3),
        small_servers=rng.randint(0, 1),
        deadline=pick((15.0, 600.0)),
    )


class Asked:
    """One request of a history, and what the test knows about it from its own notes."""

    def __init__(self, system, work, before):
        self.work, self.before, self.left = work, before, False
        self.question = list(work.prompt.words) if work.prompt.speaks else None
        self.heard = Heard(system.loop)
        self.hang_up = system.gateway.open(work.customer, work, self.heard)


class History:
    """One seed."""

    def __init__(self, seed):
        self.rng = rng = random.Random(seed)
        self.settings = any_settings(rng)
        self.system = System(self.settings)
        self.speaks = rng.random() < 0.6  # otherwise prompts have no words, and the servers leap over equal steps
        self.asked = []
        self.told = defaultdict(list)  # customer to the token rows that they have sent or heard
        self.seen = Counter()

    # -- what may happen --------------------------------------------------------------------------------------
    def ask(self):
        rng, customer = self.rng, self.rng.choice(PEOPLE)
        kind = "job" if rng.random() < 0.3 else "chat"
        words, largest = rng.randint(1, 60), rng.randint(1, 80)
        shared, own = rng.choice((0, 100, 300, 700)), rng.randint(5, 250)
        if rng.random() < 0.03:
            own = 3_000  # too long for any server
        topic, public = rng.randint(0, 1), 0
        if self.speaks:
            # All customers send the same documents. Only what the system says is published may be shared.
            public = shared if topic and rng.random() < 0.5 else 0
            text = [f"{topic}-{n}" for n in range(shared)] + [f"{rng.randint(0, 2)}+{n}" for n in range(own)] + ["write", str(words), "words"]
            prompt = Text(customer, text, public)
        else:
            prompt = Drawn(shared + own, words, len(self.asked), (customer, topic), shared // BLOCK)
        self.asked.append(Asked(self.system, Work("", customer, prompt, largest, kind, smaller=rng.random() < 0.5), len(self.told[customer])))

    def leave(self):
        inside = [a for a in self.asked if not a.heard.ends and not a.left]
        if inside:
            one = self.rng.choice(inside)
            one.left = True
            one.hang_up()

    def member(self, *states):
        found = [m for m in self.system.fleet.members.values() if m.state in states and (m.server is None or m.server.alive)]
        return self.rng.choice(found) if found else None

    def kill(self):
        if member := self.member("ready", "draining"):
            self.system.fleet.kill(member.name)

    def retire(self):
        if member := self.member("machine", "weights", "warming", "ready"):
            self.system.fleet.retire(member.name, self.rng.random() < 0.6, self.rng.choice((1.0, 30.0)))

    def order(self):
        self.system.fleet.order(self.rng.choice((MODEL, MODEL, LITTLE)), at_once=self.rng.random() < 0.3)

    def disturb(self):
        """A slow server, or one of the parts that no answer waits for is away, or back."""
        s, rng = self.system, self.rng
        what = rng.randint(0, 3)
        if what == 0 and (member := self.member("ready")):
            member.server.slow = rng.choice((1.0, 5.0))
        elif what == 1:
            s.weights.up = not s.weights.up
        elif what == 2:
            s.usage.store.up = not s.usage.store.up
        else:
            s.autoscaler.switch(not s.autoscaler.on)

    # -- the whole history --------------------------------------------------------------------------------------
    def run(self, steps=90):
        rng, s = self.rng, self.system
        for _ in range(steps):
            what = rng.choices((self.ask, self.leave, self.kill, self.retire, self.order, self.disturb), (60, 10, 4, 4, 5, 6))[0]
            what()
            self.seen[what.__name__] += 1
            self.audit()
            self.go(rng.choice((0.0, 0.01, 0.1, 0.5, 3.0)))
        # Whatever is broken is repaired, and then everything has to come to an end.
        s.weights.up = s.usage.store.up = True
        s.autoscaler.switch(True)
        for member in list(s.fleet.members.values()):
            if member.server is not None:
                member.server.slow = 1.0
        s.fleet.order(MODEL, at_once=True)
        s.autoscaler.scaling = replace(s.autoscaler.scaling, least=2)
        end = s.loop.now + 3_000
        while s.gateway.inside:
            assert s.loop.now < end, "somebody waits for ever"
            self.go(1.0)
        s.usage.flush()
        self.go(1.0)
        self.close()
        return self

    def go(self, seconds):
        """From one moment to the next one at which something happens."""
        loop = self.system.loop
        end = loop.now + seconds
        while (due := loop.next_time()) is not None and due <= end:
            before = loop._count
            loop.run_until(max(due, loop.now))
            assert loop._count - before < 5_000, "one moment does not end"
            self.audit()
        loop.run_until(end)

    # -- the books ---------------------------------------------------------------------------------------------
    def audit(self):
        """Add everything up again and compare."""
        s, rules = self.system, self.settings
        for server in s.fleet.servers():
            memory, users = server.memory, Counter()
            for run in server.batch:
                users.update(run.work.prompt.name(n) for n in range(run.shared))
            private = sum(run.private for run in server.batch)
            assert memory.private == private and {n: k for n, k in memory.blocks.items() if k} == users, "the memory is not what the batch holds"
            assert memory.held == private + BLOCK * len(users)
            assert memory.used <= memory.limit and memory.peak <= memory.limit, "more than the memory holds"
            assert set(memory._kept) == {n for n, k in memory.blocks.items() if not k}
            assert len(server.batch) <= (1 if rules.batching.mode == "one" else rules.batching.most)
            assert server._owed == sum(r.to_read for r in server.reading)
        for entry in s.router.entries.values():
            trips = list(entry.trips)
            new = [t for t in trips if t.unread]
            assert all(t.entry is entry for t in trips) and len(trips) <= rules.routing.inside
            jobs = sum(t.kind == "job" for t in new) if rules.routing.chat_first else 0
            assert (entry.unread, entry.unread_jobs, entry.longs) == (len(new), jobs, sum(t.long for t in new))
            if rules.routing.unread is not None:
                assert len(new) - jobs <= rules.routing.unread and jobs <= rules.routing.unread_jobs
        waiting = sum(bool(t.waits) for t in s.router._trips)
        assert waiting == s.router.load()["waiting"]
        inside = [a for a in self.asked if not a.heard.ends and not a.left]
        assert len(inside) == s.gateway.inside
        running = Counter(a.work.customer for a in inside)
        assert all(account.running == running[name] for name, account in s.gateway.limiter._accounts.items()), "a place was not given back"

    def close(self):
        """After the end: one result each, every word once, nothing held, nothing reserved, nothing of anybody else."""
        s = self.system
        lines = {line.id: line for line in s.usage.store.lines}
        assert len(lines) == len(s.usage.store.lines) == len(self.asked), "one line for each request"
        for one in self.asked:
            line, heard, work = lines[one.work.id], one.heard, one.work
            assert len(heard.ends) == (0 if one.left else 1), "one result for each request"
            assert line.finish == ("closed" if one.left else heard.end.finish)
            self.seen[line.finish] += 1
            self.seen["moves"] += line.moves
            if self.speaks:
                assert heard.numbers == list(range(1, len(heard.said) + 1)), "a word is missing, or came twice"
                assert heard.said == undisturbed(" ".join(one.question), len(heard.said), work.customer), "a wrong word"
            if line.finish in ("stop", "length"):
                assert line.written == min(work.largest, self.goal(one))
        for customer in PEOPLE:
            self.secrets([a for a in self.asked if a.work.customer == customer], lines)
        assert not s.router._trips and not s.router.line._accounts and not s.router._moved
        for server in s.fleet.servers():
            assert server.memory.held == 0 and not server.batch and not server.chats and not server.jobs, "something is left at a server"
        # A minute later every bucket is full again, unless a customer has used more than was taken for them.
        s.loop.run_until(s.loop.now + 3_600)
        for account in s.gateway.limiter._accounts.values():
            assert account.idle(s.loop.now), "tokens that were taken and never given back"

    @staticmethod
    def goal(one):
        """How long the answer is, by the question alone."""
        return int(one.question[-2]) if one.question else one.work.prompt.length()

    def secrets(self, asked, lines):
        """What was in the cache for one customer must be a beginning of something else that this customer has sent or
        heard, or a public one. Whoever is put back or moved finds the own words there, and that does not count."""
        unit = 1 if self.speaks else BLOCK
        rows = {
            one.work.id: one.question + one.heard.said if self.speaks else [one.work.prompt.name(n) for n in range(one.work.asked // BLOCK)]
            for one in asked
        }
        for one in asked:
            line = lines[one.work.id]
            assert line.cached <= line.prompt
            if line.cached:
                self.seen["cached"] += 1
                known = max((unit * alike(rows[line.id], row) for other, row in rows.items() if other != line.id), default=0)
                assert line.cached <= max(known, getattr(one.work.prompt, "public", 0)), f"{line.customer} got what somebody else had asked"


def alike(one, other):
    """How long the beginning is that two rows have in common."""
    n = 0
    while n < min(len(one), len(other)) and one[n] == other[n]:
        n += 1
    return n


@lru_cache
def seen_in(seed):
    """Run one history, once, and count what has happened in it."""
    return History(seed).run().seen


@pytest.mark.parametrize("seed", range(80))
def test_every_history_comes_to_a_clean_end(seed):
    seen_in(seed)


def test_the_histories_contain_what_they_are_meant_to_test():
    """Eighty histories in which nobody dies would prove little."""
    seen = Counter()
    for seed in range(80):
        seen += seen_in(seed)
    assert min(seen[name] for name in ("ask", "leave", "kill", "retire", "order", "disturb", "moves", "cached")) > 50
    assert {
        "stop",
        "length",
        "too_long",
        "token_limit",
        "running_limit",
        "request_limit",
        "busy",
        "full",
        "interrupted",
        "too_late",
        "closed",
    } <= set(seen)


# -- nobody starves -------------------------------------------------------------------------------------------------------
def crowd(chats, jobs, seconds=60.0, every=0.4, gives=None):
    """Two servers, a pile of jobs that would fill them for minutes, and a chat every ``every`` seconds."""
    system = System(
        Settings(
            model=MODEL,
            servers=2,
            routing=Routing(patience=600.0),
            limits=Limits(tokens=None, running=None),
            scaling=Scaling(signal=None),
            batching=gives or Batching(),
        )
    )
    heard = {"chat": [], "job": []}

    def ask(kind, n, words):
        one = Heard(system.loop)
        one.came = system.loop.now
        heard[kind].append(one)
        system.gateway.open(kind, Work("", kind, Drawn(300, words, (kind, n)), 200, kind), one)

    for n in range(jobs):
        ask("job", n, 150)
    for n in range(chats):
        system.loop.at(n * every, ask, "chat", n, 40)
    system.loop.run_until(seconds)
    return heard


def test_jobs_never_starve_the_chats():
    alone, beside = crowd(100, 0), crowd(100, 200)
    assert all(one.ends for one in beside["chat"]) and len(beside["chat"]) == 100
    slowest = {name: max(one.at[0] - one.came for one in h["chat"]) for name, h in (("alone", alone), ("beside", beside))}
    # Two hundred jobs may cost a chat a step or two in front of its first word, and not a place in a line of jobs.
    assert slowest["beside"] < slowest["alone"] + 1.0
    assert sum(bool(one.ends) for one in beside["job"]) > 20  # and they get on, in the gaps


def test_chats_never_starve_the_jobs():
    # Twenty chats a second, which is more than two servers can do. Without a turn for jobs none of them would get in.
    heard = crowd(3_600, 20, seconds=180, every=0.05)
    assert all(one.end.answered and one.ended_at < 180 for one in heard["job"])  # and the chats have not stopped before


# -- would they notice? ------------------------------------------------------------------------------------------------------
def names_without_owner(patch):
    whole = Text.__init__
    patch.setattr(Text, "__init__", lambda self, owner, words, public=0: whole(self, "", words, public))


def forgets_the_memory_of_who_left(patch):
    leave = ModelServer._leave
    patch.setattr(ModelServer, "_leave", lambda self, run: (leave(self, run), run.gone and self.memory.grow(1)))


def keeps_the_reservation_of_who_left(patch):
    settle = Limiter.settle
    patch.setattr(Limiter, "settle", lambda self, grant, used, now: None if used % 7 == 0 else settle(self, grant, used, now))


def goes_on_one_word_too_early(patch):
    copy = Text.copy

    def short(self):
        other = copy(self)
        if len(self.words) > self.asked:
            other = Text(self.owner, self.words[:-1], self.public)
            other.asked = self.asked
        return other

    patch.setattr(Text, "copy", short)


def tells_the_end_twice(patch):
    end = _Visit._end

    def twice(self, end_, tell):
        end(self, end_, tell)
        if end_.finish == "interrupted" and tell:
            self.listener.ended(end_)

    patch.setattr(_Visit, "_end", twice)


def never_throws_anything_away(patch):
    def grow(self, tokens):
        self.private += tokens
        self.peak = max(self.peak, self.used)

    patch.setattr(Memory, "grow", grow)


def forgets_who_waits(patch):
    ended = Router._wait
    patch.setattr(Router, "_wait", lambda self, trip: None if trip.losses and trip.kind == "job" else ended(self, trip))


def writes_no_line_for_the_refused(patch):
    write = UsageLog.write
    patch.setattr(UsageLog, "write", lambda self, line: None if line.finish == "running_limit" else write(self, line))


@pytest.mark.parametrize(
    "broken",
    [
        names_without_owner,
        forgets_the_memory_of_who_left,
        keeps_the_reservation_of_who_left,
        goes_on_one_word_too_early,
        tells_the_end_twice,
        never_throws_anything_away,
        forgets_who_waits,
        writes_no_line_for_the_refused,
    ],
    ids=lambda f: f.__name__,
)
def test_a_broken_program_is_noticed(broken, monkeypatch):
    broken(monkeypatch)
    with pytest.raises((AssertionError, KeyError)):
        for seed in range(80):
            History(seed).run()
