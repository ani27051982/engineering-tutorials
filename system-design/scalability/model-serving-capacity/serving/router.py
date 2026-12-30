"""Which server gets this request? And what if there is none, or if it dies in the middle of the answer?

The router keeps one entry for each server: what the server last said about itself, how many requests it has from here,
and a breaker. It gives a server no more than a few requests that still wait for their first word. The others wait in
one line in front of all servers. There the next free place can go to the right customer, and nobody stands behind the
wrong door.

When a server dies, the router knows every word that it has passed on. It sends the prompt and these words to another
server with the same model, which reads them and goes on with the next one.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import logging
from collections import Counter, deque
from collections.abc import Callable, Sequence
from dataclasses import replace
from typing import Any, Protocol

from serving.breaker import Breaker
from serving.engine import ModelServer, Report
from serving.line import WORD_WEIGHT, FairLine
from serving.loop import Loop
from serving.settings import BLOCK, Model, Routing
from serving.work import End, Hangup, Listener, Work

LOG = logging.getLogger("serving")

#: Seconds between two looks at every server, if its reports need not be more frequent. After two questions without an
#: answer, and without a word in between, a server is taken out.
LOOK = 1.0


class ServerClient(Protocol):
    """The way to one server."""

    def send(self, work: Work, listener: Listener) -> Hangup:
        """See :class:`~serving.work.Client`."""

    def ask(self, done: Callable[[Report | None], None]) -> None:
        """Ask for a report. None if there is no answer."""

    def look(self) -> Report | None:
        """What the server would say at this very moment, if that can be known."""


class Direct:
    """A server in the same process, for simulations and unit tests."""

    def __init__(self, server: ModelServer, old: bool = True) -> None:
        """The way to ``server``. ``old``: the router goes by reports, and one is still used when the server has gone on. So it
        gets a copy of the names of all blocks. Otherwise the router will :meth:`look` whenever it wants to know something,
        and a report says only that the server is alive."""
        self.server, self._old = server, old

    def send(self, work: Work, listener: Listener) -> Hangup:
        """See :class:`ServerClient`."""
        run = self.server.submit(work, listener)
        return lambda: self.server.cancel(run)

    def ask(self, done: Callable[[Report | None], None]) -> None:
        """See :class:`ServerClient`."""
        if not self.server.alive:
            done(None)
        else:
            done(self.server.report(copy=True) if self._old else Report(self.server.loop.now, limit=self.server.memory.limit))

    def look(self) -> Report | None:
        """See :class:`ServerClient`."""
        return self.server.report()


class Entry:
    """What the router knows about one server."""

    def __init__(self, name: str, client: ServerClient, model: Model, routing: Routing) -> None:
        self.name, self.client, self.model = name, client, model
        self.breaker = Breaker(routing.failures, routing.pause)
        self.report = Report(0.0, free=model.memory, limit=model.memory)
        self.trips: dict[_Trip, None] = {}  # what it has from here
        self.unread = 0  # of these, how many still wait for their first word,
        self.unread_jobs = 0  # and how many of those are jobs that have to stand back for chats
        self.rereads = 0  # of these, how many had words from another server
        self.longs = 0  # and how many have a long prompt
        self.fresh: dict[_Trip, tuple[Any, ...]] = {}  # blocks that it reads for us, and that no report has shown yet
        self.draining = False
        self.missed = 0
        self.asked = False  # for a report, and there is no answer yet
        self.sent = 0


class _Trip:
    """One request on its way through the router. The listener of the server that works on it."""

    def __init__(self, router: Router, work: Work, listener: Listener) -> None:
        self.router, self.work, self.listener = router, work, listener
        self.customer, self.kind = work.customer, work.kind
        self.model: str | None = router.model  # who may answer. After the first word it has to stay the same one
        self.came = router.loop.now
        self.known = self.new = 0  # tokens of it that lay at its server, and that this one had to read
        self.losses = 0  # servers that have lost it
        self.total = End("", work.written)
        self.entry: Entry | None = None
        self.waits = ""  # "line", or "moved" after a server has lost it; empty while a server has it
        self.ticket = 0
        self.unread = False  # sent, and no word has come from there yet
        self.read_at = 0.0  # when that word came
        self.reread = self.long = False
        self.hang_up: Hangup | None = None
        self.timer: list[Any] | None = None
        self.smaller: list[Any] | None = None
        self.last_word: float | None = None
        self.avoid: set[str] = set()  # servers that it was lost at. The first to be lost would be sent right back
        self.charged = work.written  # words that are on the customer's account
        self.over = False


class _Leg:
    """What one server says about one trip. Once the trip has gone on without that server, nobody listens to it."""

    def __init__(self, trip: _Trip, entry: Entry) -> None:
        self.trip, self.entry = trip, entry

    def words(self, number: int, words: Sequence[str]) -> None:
        if self.trip.entry is self.entry:
            self.trip.router._words(self.trip, number, words)

    def ended(self, end: End) -> None:
        if self.trip.entry is self.entry:
            self.trip.router._ended(self.trip, end)


class Call:
    """What the router gives to somebody who has sent a request: call it to hang up."""

    def __init__(self, router: Router, trip: _Trip) -> None:
        self._router, self._trip = router, trip

    def __call__(self) -> End:
        """Hang up. The answer is what is known about the request."""
        known = self.about()
        self._router._finish(self._trip, "closed", tell=False)
        return known

    def about(self) -> End:
        """What is known now: which server has it, and what that one had to read."""
        return self._router.about(self._trip)


class Router:
    """See the module. Also a :class:`~serving.work.Client`: the gateway sends its work here."""

    def __init__(self, loop: Loop, model: str, routing: Routing, small: str | None = None) -> None:
        """No servers yet. ``model`` is what everybody gets, ``small`` the name of the smaller one."""
        self.loop, self.model, self.routing, self.small = loop, model, routing, small
        self.entries: dict[str, Entry] = {}
        self.line: FairLine[_Trip] = FairLine(routing.fair, routing.chat_first, routing.job_turn)
        self.count: Counter[str] = Counter()
        self.pauses: list[float] = []  #: how long an answer stood still when it changed the server; the last thousand
        self.on_gone: Callable[[str], None] = lambda name: None  #: a server does not answer any more
        self._moved: deque[_Trip] = deque()
        self._turn = 0
        self._busy = self._again = False
        self._trips: dict[_Trip, None] = {}
        loop.after(routing.age or LOOK, self._look)

    # -- servers -------------------------------------------------------------------------------------------
    def add(self, name: str, client: ServerClient, model: Model) -> None:
        """A server is ready."""
        self.entries[name] = Entry(name, client, model, self.routing)
        self.entries[name].report.at = self.loop.now
        self._dispatch()

    def drain(self, name: str) -> None:
        """Send it nothing more. What it has it may finish."""
        if name in self.entries:  # it may be gone already
            self.entries[name].draining = True

    def remove(self, name: str) -> None:
        """Forget a server. Whatever it still had goes on elsewhere."""
        entry = self.entries.pop(name)
        for trip in list(entry.trips):
            hang_up = trip.hang_up
            self._ended(trip, End("lost", trip.total.written))
            if hang_up is not None:
                hang_up()

    def _look(self) -> None:
        self.loop.after(self.routing.age or LOOK, self._look)  # first, so that a mistake below is not the last look
        for entry in list(self.entries.values()):
            if entry.asked:
                continue  # a server that hangs gets one question at a time. Each of them costs a thread
            entry.asked = True
            try:
                entry.client.ask(lambda report, entry=entry, asked=self.loop.now: self._reported(entry, report, asked))
            except Exception:
                entry.asked = False
                raise

    def _reported(self, entry: Entry, report: Report | None, asked: float) -> None:
        entry.asked = False
        if self.entries.get(entry.name) is not entry:
            return
        if report is not None:
            if self.routing.age and self.routing.count_own:
                # A prompt that was not read when we asked is not in the report. It will be there all the same.
                entry.fresh = {trip: names for trip, names in entry.fresh.items() if trip.unread or trip.read_at >= asked}
                report.blocks = {*report.blocks, *(name for names in entry.fresh.values() for name in names)}
            entry.missed, entry.report = 0, report
            return
        entry.missed += 1
        # A server that writes stays in without its reports. What has ended there need not be remembered for the next one.
        entry.fresh = {trip: names for trip, names in entry.fresh.items() if not trip.over}
        if entry.missed == 2:
            self.remove(entry.name)
            self.count["gone"] += 1
            self.on_gone(entry.name)

    def load(self) -> dict[str, int]:
        """Requests of the large model, waiting here or at a server."""
        here = Counter(t.kind for t in self._trips if (t.model if t.entry is None else t.entry.model.name) == self.model)
        return {"chat": here["chat"], "job": here["job"], "waiting": len(self.line) + len(self._moved)}

    # -- a request comes, and goes ---------------------------------------------------------------------------
    def send(self, work: Work, listener: Listener) -> Call:
        """Take a request of the gateway. ``listener`` hears its words and its one end. Whoever hangs up gets an end as
        well: what the router knows about the request so far."""
        trip, routing = _Trip(self, work, listener), self.routing
        self._trips[trip] = None
        self.count["asked"] += 1
        self.line.come(trip.customer)
        self._wait(trip)
        chat = work.kind == "chat"
        trip.timer = self.loop.after(routing.patience if chat else routing.job_patience, self._out_of_patience, trip)
        self._offer_smaller(trip)
        self._dispatch()
        return Call(self, trip)

    def about(self, trip: _Trip) -> End:
        """What is known about a request that has no end yet. How far a server is with reading it, only that one knows."""
        known, entry = replace(trip.total), trip.entry
        if entry is not None:
            known.model, known.server = entry.model.name, entry.name
            if not trip.unread:
                known.read += trip.new
                known.cached += 0 if trip.losses else trip.known
        return known

    def _wait(self, trip: _Trip) -> None:
        """Stand in line. Who was lost with a server has a line of their own, and goes first."""
        if trip.losses:
            trip.waits = "moved"
            self._moved.append(trip)
        else:
            trip.waits = "line"
            self.line.put(trip)

    def _step_out(self, trip: _Trip) -> None:
        """Out of the line, if it stands in one."""
        if trip.waits == "moved":
            self._moved.remove(trip)
        elif trip.waits == "line":
            self.line.remove(trip)
        trip.waits = ""

    def _finish(self, trip: _Trip, finish: str, tell: bool = True) -> None:
        if trip.over:
            return
        self._step_out(trip)
        hang_up = trip.hang_up
        if trip.entry is not None:
            self._off(trip, None)
        trip.over = True
        self.loop.cancel(trip.timer)
        self.loop.cancel(trip.smaller)
        del self._trips[trip]
        self.line.go(trip.customer)
        self.count[finish] += 1
        trip.total.finish = finish
        if hang_up is not None:
            hang_up()
        if tell:
            trip.listener.ended(trip.total)
        self._dispatch()

    def _out_of_patience(self, trip: _Trip) -> None:
        if trip.waits:  # otherwise a server is reading it already, and a long prompt may take longer than this
            self._finish(trip, "interrupted" if trip.total.written else "busy")

    def _offer_smaller(self, trip: _Trip) -> None:
        """From a certain moment on the smaller model may answer, if there is no word until then."""
        after = self.routing.smaller_after
        if trip.kind == "chat" and trip.work.smaller and self.small and after is not None:
            trip.smaller = self.loop.at(max(self.loop.now, trip.came + after), self._to_the_smaller, trip)

    def _to_the_smaller(self, trip: _Trip) -> None:
        if not trip.waits:
            return  # a server works on it. If that one is lost before the first word, the clock is set again
        entry = self._choose(trip, self.small)
        if entry is None:
            trip.smaller = self.loop.after(0.5, self._to_the_smaller, trip)
            return
        self._step_out(trip)
        self.count["smaller"] += 1
        self._go(trip, entry)

    # -- choosing ----------------------------------------------------------------------------------------------
    def _open(self, model: str | None) -> list[Entry]:
        """The servers that may get one more request of some kind."""
        r, now = self.routing, self.loop.now
        return [e for e in self.entries.values()
                if e.model.name == model and not e.draining and len(e.trips) < r.inside and e.breaker.ready(now)
                and (r.unread is None or e.unread - e.unread_jobs < r.unread or e.unread_jobs < r.unread_jobs)]

    def _stands_back(self, trip: _Trip) -> bool:
        return trip.kind == "job" and self.routing.chat_first

    def _fits(self, entry: Entry, trip: _Trip) -> bool:
        """Whether this open server is one for this request."""
        r, work = self.routing, trip.work
        if entry.name in trip.avoid:
            return False
        if r.unread is not None:
            free = r.unread_jobs - entry.unread_jobs if self._stands_back(trip) else r.unread - entry.unread + entry.unread_jobs
            if free <= 0:
                return False
        if trip.total.written and r.rereads is not None and entry.rereads >= r.rereads:
            return False
        if r.longs is None or entry.longs < r.longs or work.asked + work.written <= r.long:
            return True
        return work.asked + work.written - self._known(work, self.view(entry)) <= r.long

    def _choose(self, trip: _Trip, model: str | None) -> Entry | None:
        found = [e for e in self._open(model) if self._fits(e, trip)]
        if not found:
            return None
        if self.routing.rule == "in turn":
            names = list(self.entries)
            entry = min(found, key=lambda e: (names.index(e.name) - self._turn) % len(names))
            self._turn = names.index(entry.name) + 1
            return entry
        views = [(e, self.view(e)) for e in found]
        if self.routing.rule == "shortest":
            return min(views, key=lambda v: v[1].waiting + v[1].running)[0]
        # The highest score wins. Of equals the one with the shorter line, or an empty fleet would fill up one by one.
        return max(views, key=lambda v: (round(self.score(trip.work, *v)["score"], 9), -v[1].waiting - v[1].running))[0]

    def view(self, entry: Entry) -> Report:
        """How this server stands, as far as the router knows."""
        if self.routing.age:
            return entry.report
        return entry.client.look() or entry.report

    def score(self, work: Work, entry: Entry, view: Report) -> dict[str, float]:
        """Three marks between 0 and 1, each as good as it can be at 1, and their weighted sum."""
        r = self.routing
        known = self._known(work, view)
        new = work.asked + work.written - known
        # Seconds until it is this prompt's turn to be read, at the speed that this server has now.
        line = view.waiting + view.unread * entry.model.per_read * view.pace
        marks = {"queue": 1 / (1 + line), "memory": max(0.0, view.free - new) / view.limit,
                 "beginning": known / (work.asked + work.written)}
        marks["score"] = (r.queue_weight * marks["queue"] + r.memory_weight * marks["memory"]
                          + r.beginning_weight * marks["beginning"])
        return marks

    @staticmethod
    def _known(work: Work, view: Report) -> int:
        """Tokens at the beginning of this prompt that lie at the server, as far as the router knows."""
        most = (work.asked + work.written - 1) // BLOCK
        blocks = view.blocks
        return BLOCK * next((n for n, name in enumerate(work.prompt.names(most)) if name not in blocks), most)

    def _dispatch(self) -> None:
        """Give the places that are free to those who wait."""
        if self._busy:  # called from inside: a server or a listener has answered at once
            self._again = True
            return
        self._busy = True
        try:
            while True:
                self._again = False
                for trip in list(self._moved):  # most of them are in the middle of an answer, so before everybody else
                    if (entry := self._choose(trip, trip.model)) is not None:
                        self._step_out(trip)
                        self._go(trip, entry)
                while len(self.line) and (servers := self._open(self.model)) and (
                        trip := self.line.take(lambda t: any(self._fits(e, t) for e in servers))) is not None:
                    trip.waits = ""
                    entry = self._choose(trip, self.model)
                    assert entry is not None
                    self._go(trip, entry)
                if not self._again:
                    return
        finally:
            self._busy = False

    def _go(self, trip: _Trip, entry: Entry) -> None:
        work = trip.work
        view = self.view(entry)
        known = self._known(work, view)
        new = work.asked + work.written - known
        if self.routing.age and self.routing.count_own:
            view.waiting += 1
            view.unread += new
            view.free = max(0, view.free - new)
            entry.fresh[trip] = tuple(work.prompt.names((work.asked + work.written) // BLOCK))
            view.blocks = {*view.blocks, *entry.fresh[trip]}
        self.line.charge(trip.customer, new)
        if trip.losses:
            trip.total.moves += 1
            self.count["moved"] += 1
        trip.known, trip.new = known, new
        trip.entry, trip.unread, trip.reread, trip.long = entry, True, trip.total.written > 0, new > self.routing.long
        trip.ticket = entry.breaker.enter()
        entry.trips[trip] = None
        entry.unread += 1
        entry.unread_jobs += self._stands_back(trip)
        entry.rereads += trip.reread
        entry.longs += trip.long
        entry.sent += 1
        # The server gets a copy: it writes into the prompt, and the router adds only what has arrived.
        copy = replace(work, prompt=work.prompt.copy())
        leg = _Leg(trip, entry)
        try:
            trip.hang_up = entry.client.send(copy, leg)
        except Exception:  # not even the call could be made, for example because no thread can be started
            LOG.exception("a call to %s", entry.name)
            self.loop.after(0.0, leg.ended, End("lost"))

    # -- what the servers say ----------------------------------------------------------------------------------
    def _read(self, trip: _Trip) -> None:
        """Its first word from this server has come, or none will."""
        entry = trip.entry
        assert entry is not None
        if trip.unread:
            trip.unread, trip.read_at = False, self.loop.now
            entry.unread -= 1
            entry.unread_jobs -= self._stands_back(trip)
            entry.rereads -= trip.reread
            entry.longs -= trip.long

    def _off(self, trip: _Trip, ok: bool | None) -> None:
        """The server and this trip have nothing to do with each other any more."""
        entry = trip.entry
        assert entry is not None
        self._read(trip)
        del entry.trips[trip]
        was = entry.breaker.opened
        entry.breaker.result(trip.ticket, ok, self.loop.now)
        if entry.breaker.opened > was:
            self.loop.after(self.routing.pause, self._dispatch)
        trip.entry = trip.hang_up = None

    def _charge(self, trip: _Trip) -> None:
        """Put the words that have come since the last time on the account of the customer."""
        self.line.charge(trip.customer, WORD_WEIGHT * (trip.total.written - trip.charged))
        trip.charged = trip.total.written

    def _words(self, trip: _Trip, number: int, words: Sequence[str]) -> None:
        total, now = trip.total, self.loop.now
        if words and number != total.written + 1:
            # One is missing or has come twice. An answer with a hole is worse than one that has to begin again.
            hang_up = trip.hang_up
            self._ended(trip, End("lost", total.written))
            if hang_up is not None:
                hang_up()
            return
        if trip.last_word is not None and trip.unread:
            total.pause = max(total.pause, now - trip.last_word)
            self.pauses.append(now - trip.last_word)
            del self.pauses[:-1000]
        total.written = trip.work.written = number
        trip.last_word = now
        for word in words:
            trip.work.prompt.add(word)  # only a Text gives words
        self.loop.cancel(trip.timer)
        self.loop.cancel(trip.smaller)
        waited = trip.unread
        entry = trip.entry
        assert entry is not None
        entry.missed = 0  # who writes is alive, however late its report is
        trip.model = entry.model.name
        entry.breaker.heard(trip.ticket, now)
        self._read(trip)
        self._charge(trip)
        trip.listener.words(number, words)
        if waited:
            self._dispatch()  # a place in front of this server is free

    def _ended(self, trip: _Trip, end: End) -> None:
        total, entry = trip.total, trip.entry
        assert entry is not None
        lost = end.finish == "lost"
        self._off(trip, None if end.finish == "full" else not lost)
        total.read += end.read
        total.again += end.again
        if trip.losses == 0:
            total.cached = end.cached
        total.put_back += end.put_back
        total.pause = max(total.pause, end.pause)
        total.model, total.server = end.model or entry.model.name, entry.name
        if end.written > total.written:  # a drawn prompt has no single words; what the server had written is out
            total.written = trip.work.written = end.written
            trip.last_word = self.loop.now
        self._charge(trip)
        if not lost:
            self._finish(trip, end.finish)
            return
        self.count["lost"] += 1
        trip.avoid.add(entry.name)
        trip.losses += 1
        trip.work.seen = max(trip.work.seen, end.seen)
        if trip.losses > self.routing.moves:
            # Some prompts kill every server they are given to. This one gets no third chance to do it.
            self._finish(trip, "interrupted")
            return
        self.loop.cancel(trip.timer)
        trip.timer = self.loop.after(self.routing.move_patience, self._out_of_patience, trip)
        self._wait(trip)
        if not total.written:
            self.loop.cancel(trip.smaller)
            self._offer_smaller(trip)
        self._dispatch()
