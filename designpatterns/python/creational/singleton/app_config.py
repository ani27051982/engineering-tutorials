"""Singleton: one shared ``AppConfig`` for the whole process.

The instance is created lazily (on first use, not at import time) and creation
is thread-safe through double-checked locking. ``reset_for_tests`` exists only
so tests can start from a clean slate; production code never calls it.

Why singletons hurt testability:

* Hidden dependency: a function that calls ``AppConfig.instance()`` does not
  show in its signature that it reads configuration.
* Shared mutable state leaks between tests: a value set in one test is still
  there in the next unless someone remembers to reset it.
* Hard to substitute: you cannot pass a fake config to one caller only.

Prefer passing a config object in as a parameter; reach for a singleton only
for things that truly must be unique per process.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from typing import Any, ClassVar

# A private token: only ``instance()`` knows it, so ``AppConfig()`` from
# outside fails loudly instead of quietly creating a second "singleton".
_CONSTRUCTION_TOKEN = object()


class AppConfig:
    """Process-wide key/value configuration, reachable via :meth:`instance`.

    Reads and writes of settings are guarded by a lock so that threads see a
    consistent dictionary.
    """

    _instance: ClassVar[AppConfig | None] = None
    _instance_lock: ClassVar[threading.Lock] = threading.Lock()
    #: How many times the constructor ran. Tests use it to prove laziness and
    #: that concurrent first calls still build only one object.
    constructions: ClassVar[int] = 0

    def __init__(self, token: object = None) -> None:
        """Do not call directly; use :meth:`AppConfig.instance`.

        Raises:
            TypeError: when called from outside the class.
        """
        if token is not _CONSTRUCTION_TOKEN:
            raise TypeError("AppConfig is a singleton; use AppConfig.instance()")
        self._settings: dict[str, Any] = {"env": "development", "log_level": "INFO"}
        self._settings_lock = threading.Lock()
        type(self).constructions += 1

    @classmethod
    def instance(cls) -> AppConfig:
        """Return the one shared instance, creating it on first call.

        Double-checked locking: the first unlocked check keeps the common path
        (instance already exists) free of lock contention; the second check,
        inside the lock, stops two threads that both saw ``None`` from each
        building an instance.
        """
        if cls._instance is None:
            with cls._instance_lock:
                if cls._instance is None:
                    cls._instance = cls(_CONSTRUCTION_TOKEN)
        return cls._instance

    @classmethod
    def reset_for_tests(cls) -> None:
        """TEST-ONLY: forget the instance so the next ``instance()`` builds a new one.

        Also zeroes :attr:`constructions`. Never call this from application
        code: anything still holding the old instance would silently diverge.
        """
        with cls._instance_lock:
            cls._instance = None
            cls.constructions = 0

    def get(self, key: str, default: Any = None) -> Any:
        """Return the setting ``key``, or ``default`` when it is not set."""
        with self._settings_lock:
            return self._settings.get(key, default)

    def set(self, key: str, value: Any) -> None:
        """Set ``key`` to ``value``. Keys must be non-empty strings.

        Raises:
            ValueError: if ``key`` is empty.
        """
        if not key:
            raise ValueError("config key must be a non-empty string")
        with self._settings_lock:
            self._settings[key] = value

    def as_dict(self) -> dict[str, Any]:
        """Return a copy of all settings (a copy, so callers cannot bypass the lock)."""
        with self._settings_lock:
            return dict(self._settings)


def main() -> None:
    """Demo: one shared ``AppConfig``, created lazily, and the guard against ``AppConfig()``.

    Run from ``designpatterns/python``::

        python3 -m creational.singleton.app_config
    """
    print("== Singleton (AppConfig) ==")
    # Nothing is built at import time: the constructor has not run yet.
    print(f"before first use -> constructions = {AppConfig.constructions}")
    first = AppConfig.instance()
    second = AppConfig.instance()
    print(f"instance() twice -> same object: {first is second} (constructions = {AppConfig.constructions})")
    print(f"defaults -> {first.as_dict()}")
    # A write through one reference is visible through every other one: it IS one object.
    first.set("log_level", "DEBUG")
    print(f"first.set('log_level', 'DEBUG'); second.get('log_level') -> {second.get('log_level')}")
    print(f"get('missing', default='n/a') -> {second.get('missing', default='n/a')}")
    try:
        AppConfig()
    except TypeError as exc:
        print(f"AppConfig() -> error: {exc}")
    try:
        first.set("", "x")
    except ValueError as exc:
        print(f"set('', 'x') -> error: {exc}")


if __name__ == "__main__":
    main()
