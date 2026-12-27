"""Unit tests for redis/persistence: save rules, CRC16 and Redis Cluster hash slots.

Author: Animesh Kumar Dubey
"""

import random

import pytest
from redis.crc import key_slot as redis_py_key_slot

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "redis" / "persistence" / "persistence.py")


def test_parse_save_rules():
    assert lesson.parse_save_rules("3600 1 300 100 60 10000") == [(3600, 1), (300, 100), (60, 10000)]
    assert lesson.parse_save_rules("") == []
    with pytest.raises(ValueError):
        lesson.parse_save_rules("60")


def test_crc16_check_value():
    # the standard check value of CRC-16/XMODEM, also quoted in the Redis Cluster spec
    assert lesson.crc16(b"123456789") == 0x31C3


@pytest.mark.parametrize("key, slot", [
    ("foo", 12182), ("bar", 5061), ("hello", 866), ("somekey", 11058),
    ("foo{hash_tag}", 2515), ("bar{hash_tag}", 2515),  # values from the CLUSTER KEYSLOT docs
])
def test_known_slots(key, slot):
    assert lesson.key_slot(key) == slot


@pytest.mark.parametrize("key, tag", [
    ("{user1000}.following", "user1000"),
    ("foo{}{bar}", "foo{}{bar}"),   # first {} is empty: hash the whole key
    ("foo{{bar}}zap", "{bar"),      # from the first { to the first } after it
    ("{a}{b}", "a"),
    ("x{y", "x{y"),                 # no closing brace
    ("plain", "plain"),
])
def test_hash_tag_rules(key, tag):
    assert lesson.hash_tag(key).decode() == tag


def test_matches_redis_py_on_random_keys():
    rng = random.Random(7)
    alphabet = "ab{}:_0123456789"
    for _ in range(2000):
        k = "".join(rng.choice(alphabet) for _ in range(rng.randint(0, 12)))
        assert lesson.key_slot(k) == redis_py_key_slot(k.encode()), k


def test_same_slot_with_and_without_hash_tags():
    assert lesson.same_slot("{u1}:a", "{u1}:b", "{u1}:c")
    assert not lesson.same_slot("u1:a", "u1:b")


class ScheduledSave:
    """A server busy with an AOF rewrite: BGSAVE SCHEDULE is accepted, the child starts a few polls later."""

    def __init__(self, status="ok"):
        self.polls, self.final_status = 0, status

    def lastsave(self):
        return 1000

    def bgsave(self, schedule):
        self.polls = 0

    def info(self, section):
        self.polls += 1
        done = self.polls > 4
        return {"rdb_bgsave_in_progress": int(self.polls in (3, 4)),
                "rdb_saves": 8 if self.polls >= 3 else 7,  # Redis counts a snapshot when it starts
                "rdb_last_bgsave_status": self.final_status if done else "ok"}


def test_bgsave_wait_does_not_mistake_a_scheduled_save_for_a_finished_one():
    server = ScheduledSave()
    assert lesson.bgsave_and_wait(server)["status"] == "ok"
    assert server.info("persistence")["rdb_saves"] == 8


def test_bgsave_wait_reports_a_failed_save():
    assert lesson.bgsave_and_wait(ScheduledSave(status="err"))["status"] == "err"
