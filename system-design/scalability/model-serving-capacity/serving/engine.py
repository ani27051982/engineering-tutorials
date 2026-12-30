"""One model server: a batch that takes a step, and then another one.

One step reads prompt tokens for those who have just come and writes one word for everybody else. It takes
``fixed + per_read * tokens read + per_word * words written`` seconds. Between two steps, and only there, somebody
may join, leave, or be put back. That is the whole machine. Everything this lesson measures follows from it.

While nothing is read, one step is like the next until somebody ends or the memory is full. A simulation takes them in
one leap. ``leap=False`` takes each of them alone, and a test shows that both give the same.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import Counter, deque
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any

from serving.loop import Loop
from serving.memory import Memory
from serving.settings import BLOCK, Batching, Model
from serving.work import End, Listener, Work


class Run:
    """One request at one server."""

    __slots__ = ("cached", "chat", "goal", "gone", "last", "listener", "order", "pause", "put_back", "read", "read_again", "seen",
                 "shared", "started", "to_read", "turn", "waited_enough", "work", "written")

    def __init__(self, work: Work, listener: Listener) -> None:
        self.work, self.listener = work, listener
        self.chat = work.kind == "chat"
        self.written = work.written  # words of the whole answer
        # What the model will do. Only the lines that compare ``written`` with it may know it before the end.
        self.goal = min(work.prompt.length(), work.largest)
        self.to_read = self.shared = 0  # tokens to read, and blocks of the memory that it uses together with others
        self.read = self.read_again = self.cached = self.put_back = 0
        # So many of its tokens have been read or written before, here or elsewhere. Reading them is reading again.
        self.seen = max(work.seen, self.tokens if work.written else 0)
        self.started = False  # its first word from this server is out
        self.last: float | None = None  # when it wrote its last word before it left the batch
        self.pause = 0.0
        self.gone = False
        self.order = 0
        self.turn: float | None = None  # a job: when it was its turn, and there was no room
        self.waited_enough = False

    @property
    def tokens(self) -> int:
        """Prompt and answer so far."""
        return self.work.asked + self.written

    @property
    def there(self) -> int:
        """How many of these lie in the memory and are read, while it is in the batch."""
        return self.tokens - self.to_read

    @property
    def private(self) -> int:
        """Tokens that it holds alone."""
        return self.tokens - self.shared * BLOCK


@dataclass
class Counts:
    """What a server has done since it was made."""

    steps: int = 0
    busy: float = 0.0  #: seconds in which a step ran
    read: int = 0
    again: int = 0  #: tokens that were read for a second time
    cached: int = 0
    written: int = 0
    put_back: int = 0
    refused: int = 0
    gaps: Counter[float] = field(default_factory=Counter)  #: seconds between two words of a chat, to how many

    def add(self, other: Counts) -> None:
        """Take over what another server has done."""
        for name, value in vars(other).items():
            setattr(self, name, getattr(self, name) + value)


@dataclass
class Report:
    """What a server says about itself. ``blocks`` are the names of the blocks in its memory."""

    at: float
    waiting: int = 0
    running: int = 0
    unread: int = 0  #: prompt tokens that it has taken and not read yet
    free: int = 0
    limit: int = 0
    pace: float = 1.0  #: how much slower than it should be its last step was
    busy: float = 0.0  #: seconds in which it has run a step, since it was made
    blocks: Any = frozenset()


class ModelServer:
    """A batch, a memory, and two lines: chats and batch jobs."""

    def __init__(self, loop: Loop, name: str, model: Model, batching: Batching, leap: bool = True) -> None:
        """Ready, with an empty memory."""
        self.loop, self.name, self.model, self.batching, self.leap = loop, name, model, batching, leap
        self.memory = Memory(model.memory)
        self.count = Counts()
        self.alive = True
        self.slow = 1.0  #: a fault: every step takes so many times as long
        self.watch: Callable[[dict[str, Any]], None] | None = None  #: gets a line for each step, and then there are no leaps
        self.reading: list[Run] = []  #: in the batch, with a prompt that is not read yet
        self.writing: list[Run] = []  #: in the batch, one word in each step
        self.chats: deque[Run] = deque()
        self.jobs: deque[Run] = deque()
        self._left = 0  # words until the first one of those who write is done
        self._hung_up = False  # somebody in the batch has left
        self._speaks = False  # somebody was here who wants every single word, and then there are no leaps
        self._owed = 0  # prompt tokens that the batch still has to read
        self._promised = 0  # tokens that the batch may need at most, for "wait" and "refuse"
        self._joined = 0
        self._chats_in_a_row = 0
        self._tell: list[Callable[[], None]] = []
        self._event: list[Any] | None = None  # the end of the step, or of the leap, that runs
        self._reads: list[tuple[Run, int]] = []  # what the step that runs reads
        self._began = self._step = 0.0
        self._slow = self._pace = 1.0  # how much slower than they should be the step that runs is, and the last one was
        self._steps = 0  # how many are in the leap; 0 if nothing runs

    @property
    def batch(self) -> list[Run]:
        """Everybody who is in the batch."""
        return self.reading + self.writing

    # -- the door ----------------------------------------------------------------------------------------
    def submit(self, work: Work, listener: Listener) -> Run:
        """Take a request. It joins at the end of the step that runs now, if there is room."""
        run = Run(work, listener)
        self._speaks = self._speaks or work.prompt.speaks
        if not self.alive or work.room > self.memory.limit:
            finish = "too_long" if self.alive else "lost"
            self.loop.after(0.0, self._end, run, finish)
            return run
        if run.written >= run.goal:  # all words were out when the other server died, and only the end was missing
            self.loop.after(0.0, self._end, run, self._finish(run))
            return run
        (self.chats if run.chat else self.jobs).append(run)
        self._wake()
        return run

    def cancel(self, run: Run) -> None:
        """Nobody listens any more. The step that runs ends as planned, and after it the memory is free."""
        run.gone = self._hung_up = True
        self._wake()

    def crash(self) -> None:
        """The process dies in the middle of a step: every request is lost, and so is the memory."""
        self._catch_up()
        self.alive = False
        self.loop.cancel(self._event)
        self._event, self._steps = None, 0
        self._owed = self._promised = 0
        for run in self.batch:
            run.seen = max(run.seen, run.there)
        lost = [*self.batch, *self.chats, *self.jobs]
        self.reading, self.writing, self._reads = [], [], []
        self.chats.clear()
        self.jobs.clear()
        self.memory = Memory(self.model.memory)
        for run in lost:
            self._end(run, "lost")

    def _end(self, run: Run, finish: str) -> None:
        if not run.gone:
            run.gone = True
            run.listener.ended(End(finish, run.written, run.read, run.read_again, run.cached, run.put_back,
                                   run.pause, model=self.model.name, server=self.name, seen=run.seen))

    @staticmethod
    def _finish(run: Run) -> str:
        return "stop" if run.work.prompt.length() <= run.work.largest else "length"

    def report(self, copy: bool = False) -> Report:
        """How it stands now. Without ``copy`` the names of the blocks go on changing with the memory."""
        self._catch_up()
        unread, waiting = self._owed, 0
        for line in (self.chats, self.jobs):
            for run in line:
                if not run.gone:  # who has left stands there until the next step
                    waiting += 1
                    unread += run.tokens
        return Report(self.loop.now, waiting, len(self.reading) + len(self.writing), unread, self.memory.free, self.memory.limit,
                      self._pace, self.count.busy, frozenset(self.memory.blocks) if copy else self.memory.blocks)

    # -- between two steps ---------------------------------------------------------------------------------
    def _wake(self) -> None:
        """Something has changed. Nobody can leap over it, so the leap ends with the step that runs now."""
        if self._event is None:
            # At the end of this instant, so that all who come at the same moment begin together.
            self._event = self.loop.after(0.0, self._between)
        elif self._steps > 1:
            self._catch_up()
            if self._steps > 1:
                self.loop.cancel(self._event)
                self._steps = 1
                self._event = self.loop.at(self._began + self._step, self._between)

    def _catch_up(self) -> None:
        """Do the steps of a leap that are over by now. The rest of the leap goes on."""
        if self._steps > 1:
            done = min(self._steps - 1, int((self.loop.now - self._began) / self._step + 1e-6))
            if done:
                self._do(done)
                self._began += done * self._step
                self._steps -= done

    def _between(self) -> None:
        """A step is over: who has finished leaves, who waits may join, and the next step begins."""
        if self._steps:
            self._do(self._steps)
            self._steps = 0
            if self._hung_up or self._left <= 0:
                self._hung_up = False
                for run in [r for r in self.reading if r.gone] + [r for r in self.writing if r.gone or r.written >= r.goal]:
                    self._leave(run)
                    self._tell.append(lambda run=run: self._end(run, self._finish(run)))
                self._left = min((r.goal - r.written for r in self.writing), default=0)
            self._speak()  # first, because the router may send the next request at once
        self._join()
        self._begin()
        self._speak()

    def _speak(self) -> None:
        tell, self._tell = self._tell, []
        for call in tell:
            call()

    def _leave(self, run: Run) -> None:
        """Out of the batch, for good or for a while. The full blocks of a prompt that is read to its end, and of the
        answer, stay for as long as nobody needs the room. Of a prompt that is read only in part nothing stays: its
        blocks get their names at the end of the reading. Whoever had blocks from the cache gives those back."""
        self._promised -= run.work.room
        run.seen = max(run.seen, run.there)
        if run.to_read:
            self.reading.remove(run)
            self._owed -= run.to_read
        else:
            self.writing.remove(run)
            run.last = self.loop.now
            self._publish(run)
        self.memory.leave(run.work.prompt, run.shared, run.private)
        run.shared = run.to_read = 0

    def _publish(self, run: Run) -> None:
        """Every full block that it has read or written gets its name, and others may use it."""
        if self.batching.share:
            full = run.tokens // BLOCK
            self.memory.publish(run.work.prompt, run.shared, full)
            run.shared = full

    # -- who may join ----------------------------------------------------------------------------------------
    def _next(self) -> deque[Run] | None:
        for line in (self.chats, self.jobs):
            while line and line[0].gone:
                line.popleft()
        if self.chats and self.jobs:
            if self._chats_in_a_row < self.batching.job_turn - 1 or self._lets_pass(self.jobs[0]):
                return self.chats
            return self.jobs
        return self.chats or self.jobs or None

    def _lets_pass(self, job: Run) -> bool:
        """It is the turn of this job, and there is no room for it. Then chats may pass it, but not for ever: after
        ``job_waits`` seconds nobody joins before it does, and it is not put back for a chat."""
        if self.batching.full == "refuse" or self._room(job) is not None:
            return False
        if job.turn is None:
            job.turn = self.loop.now
        job.waited_enough = self.loop.now - job.turn >= self.batching.job_waits
        return not job.waited_enough

    def _join(self) -> None:
        rules = self.batching
        if rules.mode == "fixed" and (self.reading or self.writing):
            return
        most = 1 if rules.mode == "one" else rules.most
        while line := self._next():
            run = line[0]
            known = self._room(run) if len(self.reading) + len(self.writing) < most else None
            if known is None:
                if run.chat and rules.give_way and (job := self._job_that_gives_way(run)):
                    self._put_back(job)
                    continue
                if rules.full != "refuse":
                    return
                line.popleft()
                self.count.refused += 1
                self._tell.append(lambda run=run: self._end(run, "full"))
                continue
            line.popleft()
            self._chats_in_a_row = self._chats_in_a_row + 1 if run.chat else 0
            self._take(run, known)

    def _known(self, run: Run) -> int:
        return self.memory.known(run.work.prompt, (run.tokens - 1) // BLOCK) if self.batching.share else 0

    def _room(self, run: Run) -> int | None:
        """How many blocks of it lie here already, if it can join now. None if it cannot."""
        rules, memory = self.batching, self.memory
        # The last token is always read, because the first word comes out of reading it.
        known = self._known(run)
        if rules.full == "put back":
            keep = rules.keep_free * memory.limit if self.reading or self.writing else 0
            return known if memory.cost(run.work.prompt, run.tokens, known) <= memory.free - keep else None
        return known if self._promised + run.work.room <= memory.limit else None

    def _job_that_gives_way(self, chat: Run) -> Run | None:
        # One that was put back three times stays. Otherwise a job could go round for ever while chats come.
        jobs = sorted((r for r in self.batch if self._may_go(r)), key=lambda r: r.order)
        if not jobs:
            return None
        # Not one of them goes for nothing: together they have to make enough room.
        if self.batching.full == "put back":
            memory, prompt = self.memory, chat.work.prompt
            known = self._known(chat)
            keep = self.batching.keep_free * memory.limit if len(jobs) < len(self.batch) else 0
            missing = memory.cost(prompt, chat.tokens, known) + keep - memory.free
            gives = self._held_by(jobs, set(prompt.names(known))) if missing > 0 else 0
        else:
            missing, gives = self._promised + chat.work.room - self.memory.limit, sum(r.work.room for r in jobs)
        return jobs[-1] if missing <= gives else None

    @staticmethod
    def _may_go(run: Run) -> bool:
        return not run.chat and run.put_back < 3 and not run.waited_enough

    def _held_by(self, jobs: list[Run], wanted: set[Any]) -> int:
        """What is free when these are gone: their own tokens, and the blocks that nobody else uses or is about to use."""
        users = Counter(name for r in jobs for name in r.work.prompt.names(r.shared))
        alone = sum(self.memory.blocks[name] == n and name not in wanted for name, n in users.items())
        return sum(r.private for r in jobs) + BLOCK * alone

    def _take(self, run: Run, known: int) -> None:
        memory, prompt = self.memory, run.work.prompt
        memory.use(prompt, 0, known)
        run.shared, run.to_read = known, run.tokens - known * BLOCK
        self._owed += run.to_read
        memory.grow(run.to_read)
        if not run.seen:
            # Of its prompt it finds so much the first time. Whoever comes back finds its own words, and that is no gift.
            run.cached = known * BLOCK
        self.count.cached += known * BLOCK
        self._promised += run.work.room
        self._joined += 1
        run.order = self._joined
        self.reading.append(run)

    def _put_back(self, run: Run) -> None:
        """Somebody has to leave the batch. It waits in front of its line, and its tokens are read again later."""
        self._leave(run)
        run.put_back += 1
        self.count.put_back += 1
        (self.chats if run.chat else self.jobs).appendleft(run)

    # -- one step --------------------------------------------------------------------------------------------
    def _begin(self) -> None:
        self._event = None
        while True:
            if not self.reading and not self.writing:
                return
            reads = self._share(self.reading) if self.reading else []
            words = len(self.writing) + sum(n == run.to_read for run, n in reads)
            if self.memory.free >= words:
                break
            # The memory is full in the middle of answers. A job leaves before a chat, and the last one who came before
            # the others. The first one always stays, so there is always somebody who gets to the end.
            self._put_back(max(self.batch, key=lambda r: (self._may_go(r), r.order)))
        model = self.model
        self._reads = reads
        self._slow = self.slow
        self._step = self.slow * (model.fixed + model.per_read * sum(n for _, n in reads) + model.per_word * words)
        self._steps = 1
        if self.leap and not reads and self.watch is None and not self._speaks:
            self._steps = min(self._left, self.memory.free // words)
        self._began = self.loop.now
        self._event = self.loop.at(self._began + self._steps * self._step, self._between)

    def _share(self, readers: list[Run]) -> list[tuple[Run, int]]:
        """Who of those who still have to read gets how much of this step."""
        order, budget = self.batching.order, self.batching.piece or self.memory.limit
        if self.batching.step is not None:
            # What is left after the words of those who write. At least one block, or a full batch would never read.
            left = self.batching.step - self.model.fixed - self.model.per_word * (len(self.writing) + 1)
            budget = min(budget, max(BLOCK, int(left / self.model.per_read)))
        if len(readers) < 2 or order == "first":
            return self._deal(readers, budget)
        short = sorted(readers, key=lambda r: r.to_read)  # equals stay in the order in which they came
        if order == "shortest" or short[0] is readers[0]:
            return self._deal(short, budget)
        # Half for the one who came first, so that a book is not overtaken for ever; the rest for the short ones.
        first = min(readers[0].to_read, (budget + 1) // 2)
        others = self._deal([r for r in short if r is not readers[0]], budget - first)
        first = min(readers[0].to_read, budget - sum(n for _, n in others))
        return [(readers[0], first), *others]

    @staticmethod
    def _deal(readers: list[Run], budget: int) -> list[tuple[Run, int]]:
        reads = []
        for run in readers:
            n = min(run.to_read, budget)
            if n:
                budget -= n
                reads.append((run, n))
        return reads

    def _do(self, steps: int) -> None:
        """``steps`` steps are over; the last one ended ``steps`` steps after ``_began``."""
        count, step, end = self.count, self._step, self._began + steps * self._step
        self._pace = self._slow
        chats = 0
        for run in self.writing:
            run.written += steps
            chats += run.chat
            if step > run.pause:
                run.pause = step
        words = steps * len(self.writing)
        self._left -= steps
        ready = [r for r, n in self._reads if self._read(r, n)]
        for run in ready:
            # The first word comes out of reading the last token, in the same step.
            words += 1
            run.written += 1
            self._left = min(self._left, run.goal - run.written) if len(self.writing) > 1 else run.goal - run.written
            if run.last is not None:  # it was put back in the middle of its answer
                run.pause = max(run.pause, end - run.last)
                count.gaps[round(end - run.last, 4)] += run.chat
        count.steps += steps
        count.busy += steps * step
        count.written += words
        if chats:
            count.gaps[round(step, 4)] += steps * chats
        self.memory.grow(words)
        for run in self.writing if self._speaks else ready:
            if run.work.prompt.speaks:  # then ``steps`` is 1
                self._tell_word(run, (run.work.prompt.write(),))
            elif not run.started:
                self._tell_word(run, ())
        if self.watch is not None:
            self.watch({"at": end, "step": step, "read": {r.work.id: n for r, n in self._reads},
                        "written": [r.work.id for r in self.writing], "held": self.memory.held, "used": self.memory.used,
                        "waiting": [r.work.id for r in (*self.chats, *self.jobs)]})
        self._reads = []

    def _read(self, run: Run, tokens: int) -> bool:
        """It has read so many tokens. True if that was the rest."""
        run.read += tokens
        self.count.read += tokens
        again = max(0, min(tokens, run.seen - run.there))  # up to where it had come before
        run.read_again += again
        self.count.again += again
        run.to_read -= tokens
        self._owed -= tokens
        if run.to_read:
            return False
        self._publish(run)
        self.reading.remove(run)
        self.writing.append(run)
        return True

    def _tell_word(self, run: Run, word: tuple[str, ...]) -> None:
        run.started = True
        if not run.gone:
            self._tell.append(lambda number=run.written: run.listener.words(number, word))
