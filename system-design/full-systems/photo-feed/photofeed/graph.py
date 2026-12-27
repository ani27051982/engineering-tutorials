"""The social graph: users, follows (two cross-shard lists), follow requests and blocks.

Data model (each table is partitioned by the first column of its key):

====================  ======================================  ============================
table                 key                                     lives on the shard of
====================  ======================================  ============================
users                 user_id (username has a unique index)   user_id
following             (follower_id, followee_id) -> state     follower_id
followers             (followee_id, follower_id)              followee_id
follow_requests       (owner_id, requester_id)                owner_id (private accounts)
blocks                (blocker_id, blocked_id)                blocker_id
====================  ======================================  ============================

"Who do I follow" (feed reads) and "who follows me" (fan-out) are both
single-shard reads because the edge is stored twice. Writing it twice is a
cross-shard write. The ``following`` row and an **outbox** entry are written
in one transaction on the follower's shard; a relay then applies the
``followers`` row on the followee's shard, idempotently, and retries until it
succeeds. If the relay is down, the follow exists for the follower (their
feed reads it at once) and the followee's follower list catches up later,
so fan-out misses that follower for a while. Posts of a pushed author made in
that time are not in the follower's feed until the relay runs: applying the
row backfills them (see :meth:`photofeed.feed.FeedService.backfill`).

A celebrity's follower list is one huge partition. Fan-out reads it in pages
(``followers_page``); in production it is also split into buckets
(``followee_id, bucket``) so one list is spread over several shards.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from dataclasses import dataclass

from photofeed.ids import id_shard


@dataclass
class User:
    """A user row."""

    user_id: int
    username: str
    private: bool
    created_ms: int

    def view(self) -> dict:
        """JSON form (ids as strings: they do not fit in a JavaScript number)."""
        return {"user_id": str(self.user_id), "username": self.username, "private": self.private}


class SocialGraph:
    """Users, follows with an outbox relay, follow requests and blocks. Thread-safe."""

    def __init__(self) -> None:
        """Start empty."""
        self.users: dict[int, User] = {}
        self.by_name: dict[str, int] = {}
        self._following: dict[int, dict[int, str]] = {}  # follower -> followee -> "accepted" | "requested"
        self._followers: dict[int, set[int]] = {}  # followee -> accepted followers
        self._requests: dict[int, set[int]] = {}  # private owner -> requesters
        self._blocks: dict[int, set[int]] = {}  # blocker -> blocked
        self._outbox: list[tuple[str, int, int]] = []
        self.on_follow_applied = None  # called (follower, followee) when a followers row is written: backfill
        self.relay_down = False
        self.relayed = 0
        self._lock = threading.RLock()

    # -- users ----------------------------------------------------------------
    def add_user(self, user: User) -> None:
        """Insert a user row; the username must be new."""
        with self._lock:
            if user.username in self.by_name:
                raise ValueError("username taken")
            self.users[user.user_id] = user
            self.by_name[user.username] = user.user_id

    def get(self, user_id: int) -> User | None:
        """The user row, or None."""
        with self._lock:
            return self.users.get(user_id)

    def set_private(self, user_id: int, private: bool) -> None:
        """Switch an account to private or public. Followers stay; going public accepts the pending requests."""
        with self._lock:
            self.users[user_id].private = private
            if not private:
                for requester in self.requests_of(user_id):
                    self.approve(user_id, requester)

    # -- follows ----------------------------------------------------------------
    def follow(self, follower: int, followee: int) -> str:
        """``"following"``, ``"requested"`` (private account), ``"already"``, ``"blocked"`` or ``"self"``."""
        with self._lock:
            if follower == followee:
                return "self"
            if self.blocked_either(follower, followee):
                return "blocked"
            cur = self._following.get(follower, {}).get(followee)
            if cur is not None:
                return "already" if cur == "accepted" else "requested"
            if self.users[followee].private:
                self._following.setdefault(follower, {})[followee] = "requested"
                self._requests.setdefault(followee, set()).add(follower)
                return "requested"
            self._following.setdefault(follower, {})[followee] = "accepted"
            self._outbox.append(("add", followee, follower))  # same transaction as the following row
            self.relay()
            return "following"

    def approve(self, owner: int, requester: int) -> bool:
        """Accept a pending request to follow a private account."""
        with self._lock:
            if requester not in self._requests.get(owner, set()):
                return False
            self._requests[owner].discard(requester)
            self._following.setdefault(requester, {})[owner] = "accepted"
            self._outbox.append(("add", owner, requester))
            self.relay()
            return True

    def unfollow(self, follower: int, followee: int) -> bool:
        """Remove a follow or a pending request; True if there was one."""
        with self._lock:
            state = self._following.get(follower, {}).pop(followee, None)
            if state is None:
                return False
            self._requests.get(followee, set()).discard(follower)
            if state == "accepted":
                self._outbox.append(("remove", followee, follower))
                self.relay()
            return True

    def relay(self) -> list[tuple[str, int, int]]:
        """Apply pending outbox entries to the followers lists (idempotent); returns them.

        Every applied ``add`` calls ``on_follow_applied`` (the feed backfill):
        posts fanned out while the followers row was missing never reached
        that follower, so their recent posts are pushed now.
        """
        with self._lock:
            if self.relay_down:
                return []
            done = []
            while self._outbox:
                op, followee, follower = self._outbox.pop(0)
                if op == "add":
                    self._followers.setdefault(followee, set()).add(follower)
                    if self.on_follow_applied is not None:
                        self.on_follow_applied(follower, followee)
                else:
                    self._followers.get(followee, set()).discard(follower)
                done.append((op, followee, follower))
            self.relayed += len(done)
            return done

    def outbox_depth(self) -> int:
        """Cross-shard follower-list writes not applied yet."""
        with self._lock:
            return len(self._outbox)

    # -- blocks -----------------------------------------------------------------
    def block(self, blocker: int, blocked: int) -> None:
        """Block: also removes follows and requests in both directions."""
        with self._lock:
            self._blocks.setdefault(blocker, set()).add(blocked)
            for a, b in ((blocker, blocked), (blocked, blocker)):
                self.unfollow(a, b)

    def unblock(self, blocker: int, blocked: int) -> None:
        """Remove a block (follows are not restored)."""
        with self._lock:
            self._blocks.get(blocker, set()).discard(blocked)

    def blocked_either(self, a: int, b: int) -> bool:
        """True if ``a`` blocked ``b`` or ``b`` blocked ``a`` (both shards are read)."""
        with self._lock:
            return b in self._blocks.get(a, ()) or a in self._blocks.get(b, ())

    # -- reads ------------------------------------------------------------------
    def follows(self, follower: int, followee: int) -> bool:
        """True if the follow is accepted (read from the follower's shard)."""
        with self._lock:
            return self._following.get(follower, {}).get(followee) == "accepted"

    def following_of(self, user: int) -> list[int]:
        """Accepted followees, sorted."""
        with self._lock:
            return sorted(k for k, v in self._following.get(user, {}).items() if v == "accepted")

    def follower_count(self, user: int) -> int:
        """Size of the followers list (on the followee's shard)."""
        with self._lock:
            return len(self._followers.get(user, ()))

    def followers_page(self, user: int, after: int = -1, limit: int = 1_000) -> list[int]:
        """Followers with id greater than ``after``, ascending (fan-out reads in pages with a checkpoint)."""
        with self._lock:
            fs = sorted(f for f in self._followers.get(user, ()) if f > after)
        return fs[:limit]

    def requests_of(self, owner: int) -> list[int]:
        """Pending follow requests of a private account."""
        with self._lock:
            return sorted(self._requests.get(owner, ()))

    def can_view(self, viewer: int, author: int) -> bool:
        """May ``viewer`` see ``author``'s posts and stories? (author, or not blocked and public or followed)."""
        if viewer == author:
            return True
        with self._lock:
            if self.blocked_either(viewer, author):
                return False
            user = self.users.get(author)
            if user is None:
                return False
            return not user.private or self.follows(viewer, author)

    def rows_per_logical(self) -> dict[int, int]:
        """Rows each logical shard holds (users, following, followers, requests, blocks)."""
        out: dict[int, int] = {}
        with self._lock:
            for u in self.users:
                out[id_shard(u)] = out.get(id_shard(u), 0) + 1
            for table in (self._following, self._followers, self._requests, self._blocks):
                for k, rows in table.items():
                    out[id_shard(k)] = out.get(id_shard(k), 0) + len(rows)
        return out
