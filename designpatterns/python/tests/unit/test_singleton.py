"""Unit tests for the Singleton pattern (creational/singleton).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
import time
from collections.abc import Iterator

import pytest

from creational.singleton import AppConfig

pytestmark = pytest.mark.unit


@pytest.fixture(autouse=True)
def fresh_singleton() -> Iterator[None]:
    # Singletons leak state between tests; resetting around each test is the
    # price we pay (and the reason the README warns about them).
    AppConfig.reset_for_tests()
    yield
    AppConfig.reset_for_tests()


def test_instance_returns_same_object() -> None:
    assert AppConfig.instance() is AppConfig.instance()


def test_creation_is_lazy() -> None:
    assert AppConfig.constructions == 0
    AppConfig.instance()
    assert AppConfig.constructions == 1


def test_direct_construction_is_rejected() -> None:
    with pytest.raises(TypeError):
        AppConfig()


def test_settings_are_shared_between_callers() -> None:
    AppConfig.instance().set("feature_x", True)
    assert AppConfig.instance().get("feature_x") is True


def test_get_returns_default_for_missing_key() -> None:
    assert AppConfig.instance().get("missing", 42) == 42


def test_set_rejects_empty_key() -> None:
    with pytest.raises(ValueError):
        AppConfig.instance().set("", 1)


def test_as_dict_is_a_copy() -> None:
    snapshot = AppConfig.instance().as_dict()
    snapshot["env"] = "hacked"
    assert AppConfig.instance().get("env") == "development"


def test_concurrent_first_calls_build_exactly_one_instance(monkeypatch: pytest.MonkeyPatch) -> None:
    # The constructor is so short that threads rarely switch inside it, and the
    # test would pass without the lock too. A short sleep lets every thread in.
    original_init = AppConfig.__init__

    def slow_init(self: AppConfig, token: object = None) -> None:
        time.sleep(0.01)
        original_init(self, token)

    monkeypatch.setattr(AppConfig, "__init__", slow_init)
    threads_count = 32
    barrier = threading.Barrier(threads_count)
    seen: list[AppConfig] = []
    seen_lock = threading.Lock()

    def worker() -> None:
        barrier.wait()  # release every thread at once to maximise the race
        instance = AppConfig.instance()
        with seen_lock:
            seen.append(instance)

    threads = [threading.Thread(target=worker) for _ in range(threads_count)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()

    assert len({id(i) for i in seen}) == 1
    assert AppConfig.constructions == 1


def test_reset_for_tests_gives_a_new_instance() -> None:
    first = AppConfig.instance()
    first.set("k", "v")
    AppConfig.reset_for_tests()
    second = AppConfig.instance()
    assert second is not first
    assert second.get("k") is None
