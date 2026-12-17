"""Integration tests for redis/persistence against the real server: BGSAVE, role, cluster refusal.

Author: Animesh Kumar Dubey
"""

import os

import pytest
import redis

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "redis" / "persistence" / "persistence.py")


@pytest.fixture
def r():
    require("redis")
    client = redis.Redis.from_url(os.environ.get("REDIS_URL", lesson.DEFAULT_URL), decode_responses=True)
    lesson.reset(client)
    yield client
    lesson.reset(client)
    client.close()


def test_bgsave_finishes_ok(r):
    result = lesson.bgsave_and_wait(r)
    assert result == {"accepted": True, "status": "ok", "lastsave_not_older": True}
    assert r.info("persistence")["rdb_bgsave_in_progress"] == 0


def test_settings_are_readable(r):
    settings = lesson.persistence_settings(r)
    assert settings["appendonly"] in ("yes", "no")
    assert settings["appendfsync"] in ("always", "everysec", "no")
    lesson.parse_save_rules(settings["save"])  # whatever the server uses must parse


def test_role_is_master(r):
    assert lesson.replication_role(r) == "master"
    assert r.execute_command("ROLE")[0] == "master"


def test_wait_with_no_replicas(r):
    assert r.wait(0, 0) == 0


def test_cluster_keyslot_refused_on_standalone(r):
    if r.info("cluster")["cluster_enabled"]:
        pytest.skip("this server runs in cluster mode")
    assert lesson.server_keyslot(r, "foo") is None
