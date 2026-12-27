"""Persistence and scaling: RDB, AOF, BGSAVE, replication, Sentinel, Cluster hash slots.

Author: Animesh Kumar Dubey

What it teaches
    Redis keeps all data in memory. Persistence decides what survives a restart:

    - RDB: a point-in-time snapshot written by a forked child (BGSAVE, or automatically by the
      ``save`` rules such as "after 300 s if at least 100 keys changed"). Compact, fast to load,
      but everything since the last snapshot is lost in a crash.
    - AOF: an append-only log of every write, fsynced every second by default (appendfsync
      everysec), rewritten in the background when it grows. Loses at most about one second.
    - Both: the usual production choice. Since Redis 7 the AOF is a directory of files with a
      manifest, and its base file uses the RDB format (aof-use-rdb-preamble), so restarts are
      fast and losses are small.

    Replication copies a master's data to replicas asynchronously (REPLICAOF host port).
    Sentinel watches a master and promotes a replica when it dies. Redis Cluster splits the
    keyspace into 16384 hash slots spread over several masters; a key's slot is
    CRC16(key) mod 16384, or CRC16 of the part inside the first {...} (a hash tag).

How to run
    python redis/persistence/persistence.py      (REDIS_URL, default redis://localhost:6379/0)

    The lesson only READS server settings and runs one BGSAVE. It never changes the
    configuration, never runs REPLICAOF (that would turn the shared server into a replica and
    wipe its data), and cluster commands are refused because this server is not a cluster,
    so the slot calculation is done in Python and checked against values from the Redis docs.

Gotchas worth remembering
    - Replication is asynchronous: a write acknowledged by the master can be lost if the
      master dies before a replica got it. WAIT n timeout narrows the window but does not
      make Redis strongly consistent.
    - BGSAVE returns at once; the save runs in a child process. Wait for
      rdb_bgsave_in_progress to drop to 0 and check rdb_last_bgsave_status, do not sleep.
    - BGSAVE SCHEDULE may start the save later (after a running AOF rewrite). Until then
      rdb_bgsave_in_progress is 0 too, so also check that rdb_saves went up.
    - LASTSAVE has one-second resolution: two saves in the same second look identical.
    - In a cluster, a multi-key command (MGET, a MULTI, a Lua script) works only if all its
      keys hash to one slot. Hash tags make related keys share a slot on purpose.
"""

from __future__ import annotations

import os
import sys
import time

import redis

DEFAULT_URL = "redis://localhost:6379/0"
PREFIX = "t:persistence:"
SLOTS = 16384


def key(*parts) -> str:
    return PREFIX + ":".join(str(p) for p in parts)


def reset(r: redis.Redis) -> int:
    keys = list(r.scan_iter(match=PREFIX + "*", count=500))
    if keys:
        r.unlink(*keys)
    return len(keys)


# --- RDB / AOF settings --------------------------------------------------------------------

def parse_save_rules(value: str) -> list[tuple[int, int]]:
    """``save "3600 1 300 100 60 10000"`` -> [(3600, 1), (300, 100), (60, 10000)].

    Each pair means: snapshot if at least <changes> writes happened in <seconds>. An empty
    string means automatic snapshots are off.
    """
    numbers = [int(x) for x in value.split()]
    if len(numbers) % 2:
        raise ValueError("save rules come in (seconds, changes) pairs")
    return list(zip(numbers[::2], numbers[1::2]))


def persistence_settings(r: redis.Redis) -> dict:
    """CONFIG GET for the persistence settings (read only)."""
    names = ("save", "appendonly", "appendfsync", "aof-use-rdb-preamble", "dir", "dbfilename")
    settings = {}
    for name in names:
        settings.update(r.config_get(name))
    return settings


def bgsave_and_wait(r: redis.Redis, timeout: float = 60.0) -> dict:
    """Ask for a background snapshot and wait until the child process has finished.

    Uses BGSAVE SCHEDULE (it waits for a running AOF rewrite instead of failing). If another
    client's BGSAVE is already running, wait for it and ask again. ``rdb_saves`` goes up when a
    snapshot starts: until then a scheduled one is still waiting. Returns facts, not times.
    """
    before = r.lastsave()
    deadline = time.monotonic() + timeout
    accepted = False
    while not accepted and time.monotonic() < deadline:
        try:
            saves_before = r.info("persistence")["rdb_saves"]
            r.bgsave(schedule=True)
            accepted = True
        except redis.ResponseError as e:
            if "already in progress" not in str(e):
                raise
            time.sleep(0.05)
    while accepted and time.monotonic() < deadline:
        info = r.info("persistence")
        if info["rdb_saves"] > saves_before and not info["rdb_bgsave_in_progress"]:
            return {"accepted": accepted, "status": info["rdb_last_bgsave_status"],
                    "lastsave_not_older": r.lastsave() >= before}
        time.sleep(0.05)
    raise TimeoutError("BGSAVE did not finish in time")


# --- replication ---------------------------------------------------------------------------

def replication_role(r: redis.Redis) -> str:
    """INFO replication -> role: 'master' or 'slave' (the field still uses the old word)."""
    return r.info("replication")["role"]


# --- cluster hash slots --------------------------------------------------------------------

def crc16(data: bytes) -> int:
    """CRC16-CCITT (XModem): polynomial 0x1021, initial value 0, as in the Cluster spec."""
    crc = 0
    for byte in data:
        crc ^= byte << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x1021) if crc & 0x8000 else (crc << 1)
            crc &= 0xFFFF
    return crc


def hash_tag(k: str | bytes) -> bytes:
    """The part of the key that is hashed: the text between the first '{' and the next '}'.

    Only if that part is non-empty; ``foo{}{bar}`` hashes the WHOLE key, because the first
    pair is empty, and ``{a}{b}`` hashes ``a``.
    """
    data = k.encode() if isinstance(k, str) else k
    start = data.find(b"{")
    if start != -1:
        end = data.find(b"}", start + 1)
        if end > start + 1:
            return data[start + 1:end]
    return data


def key_slot(k: str | bytes) -> int:
    """The hash slot Redis Cluster uses for a key (what CLUSTER KEYSLOT answers)."""
    return crc16(hash_tag(k)) % SLOTS


def server_keyslot(r: redis.Redis, k: str) -> int | None:
    """Ask the server with CLUSTER KEYSLOT; None when cluster support is disabled."""
    try:
        return r.execute_command("CLUSTER", "KEYSLOT", k)
    except redis.ResponseError as e:
        if "cluster support disabled" in str(e):
            return None
        raise


def same_slot(*keys: str) -> bool:
    """Could these keys be used in one MGET / MULTI / script on a cluster?"""
    return len({key_slot(k) for k in keys}) == 1


def demo(r: redis.Redis, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731

    p("== RDB save rules ==")
    rules = parse_save_rules("3600 1 300 100 60 10000")  # the default since Redis 7
    for seconds, changes in rules:
        p(f"snapshot after {seconds:>4} s if at least {changes:>5} writes")
    p("empty save rules ->", parse_save_rules(""), "(automatic snapshots off)")

    p("\n== BGSAVE and LASTSAVE ==")
    r.mset({key("order", 1): "paid", key("order", 2): "shipped"})
    result = bgsave_and_wait(r)
    p("BGSAVE accepted:", result["accepted"])
    p("snapshot finished, rdb_last_bgsave_status:", result["status"])
    p("LASTSAVE did not go backwards:", result["lastsave_not_older"])

    p("\n== Replication ==")
    p("INFO replication role:", replication_role(r))
    p("ROLE first element:", r.execute_command("ROLE")[0])
    p("WAIT 0 0 (replicas that acknowledged our writes):", r.wait(0, 0))
    p("REPLICAOF is not run here: it would turn this shared server into a replica")

    p("\n== Cluster hash slots ==")
    p("CLUSTER KEYSLOT on this server:", server_keyslot(r, "foo"), "(None = cluster support disabled)")
    p("CRC16 check value of '123456789' is 0x31C3:", hex(crc16(b"123456789")))
    for k in ("foo", "bar", "hello", "somekey", "foo{hash_tag}", "bar{hash_tag}"):
        p(f"slot({k!r}) = {key_slot(k)}")
    a, b = "{user1000}.following", "{user1000}.followers"
    p(f"{a} and {b} share slot {key_slot(a)}:", same_slot(a, b))
    p("user1000.following and user1000.followers share a slot:", same_slot("user1000.following", "user1000.followers"))
    p("hash tag of 'foo{}{bar}' is the whole key:", hash_tag("foo{}{bar}").decode())
    p("hash tag of '{a}{b}':", hash_tag("{a}{b}").decode(), "| of 'x{y':", hash_tag("x{y").decode())


def main() -> None:
    r = redis.Redis.from_url(os.environ.get("REDIS_URL", DEFAULT_URL), decode_responses=True)
    reset(r)
    demo(r, sys.stdout)
    print("\n== Server settings (vary by server, not part of the golden output) ==")
    for name, value in persistence_settings(r).items():
        print(f"{name}: {value!r}")
    info = r.info("persistence")
    print("aof_enabled:", info["aof_enabled"], "| rdb_changes_since_last_save:", info["rdb_changes_since_last_save"])
    print("connected replicas:", r.info("replication")["connected_slaves"])


if __name__ == "__main__":
    main()
