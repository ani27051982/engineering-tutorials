"""Replicated queues: a Raft-like quorum queue against classic mirroring.

One queue, three nodes, and the question "which confirmed messages survive
when nodes fail?". Both classes take the same calls (``publish``, ``take``,
``ack``, ``crash``, ``restart``, ``tick``) so the worked example and the
simulation can drive either with the same failure sequence.

:class:`QuorumQueue` (Raft-like, the design of RabbitMQ quorum queues):

* one **leader** appends every operation (enqueue, ack) to its log; the
  followers copy the log (``lag_ms`` models a slow follower);
* an entry is **committed** when a majority (2 of 3) holds it; a publish is
  confirmed only then;
* when the leader dies, after ``election_timeout_ms`` a new leader is
  elected, but only with a majority alive, and only a node whose log is at
  least as up to date (last term, then length) as the others can win, so
  every committed entry is on the new leader;
* a node that comes back keeps its log on disk and catches up from the leader.

The price is availability: with a majority down nothing is confirmed and
nothing is consumed (CP in CAP terms).

:class:`MirroredQueue` (a simplified model of classic mirrored queues with
``ha-sync-mode: manual``):

* the leader confirms once every live mirror holds the message (no quorum);
* a mirror that restarts comes back **empty and unsynchronised**: it gets new
  messages but not the backlog; a node that is down while another one leads
  misses what happens and is unsynchronised too;
* when the leader dies, the oldest synchronised mirror is promoted. If none
  is left, ``promote="when-synced"`` keeps the queue unavailable until a
  synchronised node returns, and ``promote="always"`` promotes an
  unsynchronised mirror: the queue stays available and the backlog it never
  had is **lost although every message was confirmed**.

RabbitMQ deprecated classic queue mirroring and removed it in 4.0 in favour
of quorum queues; the model is here to show why.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import OrderedDict
from dataclasses import dataclass

from amqp_broker.clock import Clock


class Unavailable(Exception):
    """No leader (or no majority): the publish or the consume cannot be served now."""


@dataclass(frozen=True)
class Entry:
    """One log entry: an operation on the queue in some term."""

    term: int
    op: str  # "enq", "ack" or "noop" (a new leader's first entry)
    msg_id: str | None
    at: float  # when the leader appended it (followers with a lag see it later)


class QuorumQueue:
    """A queue replicated by a Raft-like log on ``nodes`` (see the module docstring)."""

    kind = "quorum"

    def __init__(self, clock: Clock, nodes: tuple[str, ...] = ("A", "B", "C"), election_timeout_ms: float = 500,
                 lag_ms: dict[str, float] | None = None, vote_rule: str = "up_to_date") -> None:
        """``vote_rule="any"`` elects the first live node by name (the bug the Raft vote rule prevents)."""
        if vote_rule not in ("up_to_date", "any"):
            raise ValueError("vote_rule is 'up_to_date' or 'any'")
        self.clock = clock
        self.nodes = tuple(nodes)
        self.logs: dict[str, list[Entry]] = {n: [] for n in nodes}
        self.alive = {n: True for n in nodes}
        self.term = 1
        self.leader: str | None = nodes[0]
        self.commit_index = 0  # number of committed entries
        self.election_timeout_ms = election_timeout_ms
        self.lag_ms = dict(lag_ms or {})
        self.vote_rule = vote_rule
        self.leaderless_since: float | None = None
        self.elections = 0
        self._ready: OrderedDict[str, None] = OrderedDict()  # applied state: committed enq minus committed ack
        self._applied = 0
        self._in_flight: dict[str, None] = {}  # delivered by the current leader, ack not committed yet
        self._confirmed: list[str] = []
        self._ever_confirmed: set[str] = set()
        self._match = {n: 0 for n in nodes}  # entries known to agree with the current leader's log

    @property
    def majority(self) -> int:
        """Votes or copies needed: more than half of all nodes (dead ones count)."""
        return len(self.nodes) // 2 + 1

    def available(self) -> bool:
        """A leader that can reach a majority (so it can commit)."""
        return self.leader is not None and sum(self.alive.values()) >= self.majority

    def publish(self, msg_id: str) -> None:
        """Append an enqueue at the leader; it is confirmed once committed (see ``tick``)."""
        if not self.available():
            raise Unavailable("no leader with a majority")
        self.logs[self.leader].append(Entry(self.term, "enq", msg_id, self.clock.now_ms()))
        self._replicate()

    def take(self) -> str | None:
        """Deliver the oldest committed message not already in flight on this leader."""
        if not self.available():
            raise Unavailable("no leader with a majority")
        for msg_id in self._ready:
            if msg_id not in self._in_flight:
                self._in_flight[msg_id] = None
                return msg_id
        return None

    def ack(self, msg_id: str) -> None:
        """Append an ack; the message leaves the queue when the ack is committed."""
        if not self.available():
            raise Unavailable("no leader with a majority")
        self.logs[self.leader].append(Entry(self.term, "ack", msg_id, self.clock.now_ms()))
        self._replicate()

    def confirmed(self) -> list[str]:
        """Message ids confirmed since the last call (committed enqueues)."""
        out, self._confirmed = self._confirmed, []
        return out

    def ready_ids(self) -> list[str]:
        """Committed messages not yet acked, in order (the leader's view)."""
        return list(self._ready)

    def safe_copies(self) -> int:
        """Live nodes whose log holds every committed entry (copies that survive the next crash)."""
        lead = self.logs[self.leader] if self.leader else max(self.logs.values(), key=len)
        return sum(1 for n in self.nodes if self.alive[n] and len(self.logs[n]) >= self.commit_index
                   and self.logs[n][:self.commit_index] == lead[:self.commit_index])

    def crash(self, node: str) -> None:
        """``node`` stops; if it was the leader the cluster is leaderless until an election."""
        self.alive[node] = False
        if node == self.leader:
            self.leader = None
            self.leaderless_since = self.clock.now_ms()
            self._in_flight.clear()  # deliveries of a dead leader are redelivered by the next one

    def restart(self, node: str) -> None:
        """``node`` comes back with its log (Raft persists it) and catches up from the leader."""
        self.alive[node] = True
        if self.leader is None and self.leaderless_since is None:
            self.leaderless_since = self.clock.now_ms()
        self._replicate()

    def tick(self) -> None:
        """Elect if leaderless long enough, then replicate and commit."""
        now = self.clock.now_ms()
        if self.leader is None and self.leaderless_since is not None \
                and now - self.leaderless_since >= self.election_timeout_ms:
            self._elect(now)
        self._replicate()

    def _elect(self, now: float) -> None:
        live = [n for n in self.nodes if self.alive[n]]
        if len(live) < self.majority:
            return  # no majority to vote: stay leaderless
        if self.vote_rule == "up_to_date":
            def freshness(n: str) -> tuple[int, int]:
                log = self.logs[n]
                return (log[-1].term if log else 0, len(log))
            best = max(freshness(n) for n in live)
            winner = next(n for n in live if freshness(n) == best)
        else:
            winner = live[0]
        self.term += 1
        self.leader = winner
        self._match = {n: 0 for n in self.nodes}  # check every follower against the new leader once
        self.leaderless_since = None
        self.elections += 1
        self._in_flight.clear()
        # A new leader cannot know what the old one committed beyond its own log.
        self.commit_index = min(self.commit_index, len(self.logs[winner]))
        self._rebuild_state()
        self.logs[winner].append(Entry(self.term, "noop", None, now))

    def _rebuild_state(self) -> None:
        self._ready = OrderedDict()
        self._applied = 0
        self._apply()

    def _replicate(self) -> None:
        if self.leader is None:
            return
        now = self.clock.now_ms()
        lead = self.logs[self.leader]
        for n in self.nodes:
            if n == self.leader or not self.alive[n]:
                continue
            log = self.logs[n]
            limit = min(len(log), len(lead))
            k = min(self._match[n], limit)  # longest prefix that agrees with the leader
            while k < limit and log[k] == lead[k]:
                k += 1
            if k < len(log):
                del log[k:]  # entries the leader does not have are discarded
            lag = self.lag_ms.get(n, 0.0)
            for i in range(k, len(lead)):
                e = lead[i]
                if e.at + lag > now:
                    break
                log.append(e)
            self._match[n] = len(log)
        if sum(self.alive.values()) < self.majority:
            return
        for idx in range(len(lead), self.commit_index, -1):
            if lead[idx - 1].term != self.term:
                break  # only entries of the current term are committed by counting (Raft)
            copies = sum(1 for n in self.nodes if self.alive[n] and len(self.logs[n]) >= idx
                         and self.logs[n][idx - 1] == lead[idx - 1])
            if copies >= self.majority:
                self.commit_index = idx
                break
        self._apply()

    def _apply(self) -> None:
        lead = self.logs[self.leader] if self.leader else []
        while self._applied < self.commit_index and self._applied < len(lead):
            e = lead[self._applied]
            self._applied += 1
            if e.op == "enq":
                self._ready[e.msg_id] = None
                if e.msg_id not in self._ever_confirmed:
                    self._ever_confirmed.add(e.msg_id)
                    self._confirmed.append(e.msg_id)
            elif e.op == "ack":
                self._ready.pop(e.msg_id, None)
                self._in_flight.pop(e.msg_id, None)


class MirroredQueue:
    """Classic mirroring: confirm when live mirrors hold it; restarted mirrors come back empty."""

    kind = "mirrored"

    def __init__(self, clock: Clock, nodes: tuple[str, ...] = ("A", "B", "C"), promote: str = "always",
                 promote_delay_ms: float = 500) -> None:
        """``promote`` is ``"always"`` or ``"when-synced"`` (``ha-promote-on-failure``)."""
        if promote not in ("always", "when-synced"):
            raise ValueError("promote is 'always' or 'when-synced'")
        self.clock = clock
        self.nodes = tuple(nodes)
        self.contents: dict[str, OrderedDict[str, None]] = {n: OrderedDict() for n in nodes}
        self.alive = {n: True for n in nodes}
        self.synced = {n: True for n in nodes}
        self.leader: str | None = nodes[0]
        self.promote = promote
        self.promote_delay_ms = promote_delay_ms
        self.leaderless_since: float | None = None
        self.elections = 0
        self._in_flight: dict[str, None] = {}
        self._confirmed: list[str] = []

    def available(self) -> bool:
        """There is a leader (no quorum needed)."""
        return self.leader is not None

    def publish(self, msg_id: str) -> None:
        """Write to the leader and every live mirror, then confirm."""
        if self.leader is None:
            raise Unavailable("no leader")
        for n in self.nodes:
            if self.alive[n]:
                self.contents[n][msg_id] = None
        self._confirmed.append(msg_id)

    def take(self) -> str | None:
        """Deliver the leader's oldest message not in flight."""
        if self.leader is None:
            raise Unavailable("no leader")
        for msg_id in self.contents[self.leader]:
            if msg_id not in self._in_flight:
                self._in_flight[msg_id] = None
                return msg_id
        return None

    def ack(self, msg_id: str) -> None:
        """Remove from the leader and every live mirror."""
        if self.leader is None:
            raise Unavailable("no leader")
        for n in self.nodes:
            if self.alive[n]:
                self.contents[n].pop(msg_id, None)
        self._in_flight.pop(msg_id, None)

    def confirmed(self) -> list[str]:
        """Message ids confirmed since the last call."""
        out, self._confirmed = self._confirmed, []
        return out

    def ready_ids(self) -> list[str]:
        """The leader's messages, in order."""
        return list(self.contents[self.leader]) if self.leader else []

    def safe_copies(self) -> int:
        """Live synchronised nodes (a copy of every message the queue holds)."""
        return sum(1 for n in self.nodes if self.alive[n] and self.synced[n])

    def crash(self, node: str) -> None:
        """``node`` stops; a dead leader leaves the queue leaderless until a promotion."""
        self.alive[node] = False
        if node == self.leader:
            self.leader = None
            self.leaderless_since = self.clock.now_ms()
            self._in_flight.clear()
        elif self.leader is not None:
            self.synced[node] = False  # the queue goes on without it

    def _lead(self, node: str) -> None:
        """``node`` takes over; whoever is down now will miss what it does."""
        self.leader = node
        self.leaderless_since = None
        self.elections += 1
        for n in self.nodes:
            self.synced[n] = n == node or (self.alive[n] and self.synced[n])

    def restart(self, node: str) -> None:
        """A mirror rejoins empty and unsynchronised, unless the queue has no leader and it was synced."""
        self.alive[node] = True
        if self.leader is None and self.synced[node]:
            self._lead(node)  # the last synchronised node recovers the queue from its disk
            return
        self.contents[node] = OrderedDict()
        self.synced[node] = False

    def tick(self) -> None:
        """Promote a mirror once the promotion delay has passed."""
        now = self.clock.now_ms()
        if self.leader is not None or self.leaderless_since is None \
                or now - self.leaderless_since < self.promote_delay_ms:
            return
        live = [n for n in self.nodes if self.alive[n]]
        synced = [n for n in live if self.synced[n]]
        if synced:
            winner = synced[0]
        elif live and self.promote == "always":
            winner = live[0]  # what the dead leader had and this mirror never got is gone
        else:
            return
        self._lead(winner)
