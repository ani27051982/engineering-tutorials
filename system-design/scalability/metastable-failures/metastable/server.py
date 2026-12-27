"""``make run``: the shop on real ports and in real time, small enough to knock over by hand.

It is half the size of the shop in the examples: 50 prices and 15 queries a second. It is built as usual,
without the fixes, so that it can get stuck. ``SHOP=full make run`` has every fix.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import logging
import os
import signal
import sys
import threading
from collections.abc import Mapping
from pathlib import Path

from metastable.guard import Plan
from metastable.keys import Keys, make_login
from metastable.live import LiveShop
from metastable.loop import RealTime
from metastable.settings import FULL, USUAL, Settings

LOG = logging.getLogger("metastable")

#: The port of ``make run`` and ``make run-all``.
PORT = 18159
#: Visits a second in the background. The danger begins at 15 / 6 = 2.5.
PEOPLE = 25.0
_SMALL = {"price_workers": 2, "db_limit": 3, "products": 250}
#: As usually built. The line of the price service is fifteen seconds long, or a forgotten terminal fills the memory.
SMALL = USUAL.but(**_SMALL, queue_cap=15.0)
SMALL_FULL = FULL.but(**_SMALL, in_flight=30)


class Service:
    """A :class:`~metastable.live.LiveShop` that lives in real time, with its guard on a thread of its own."""

    def __init__(self, settings: Settings, keys: Keys, port: int = 0, guard_on: bool = False, reloads: float = 2.0,
                 people: float = 0.0) -> None:
        """Everything runs when this returns. The guard always looks; it acts only if ``guard_on``.

        ``people`` visits a second come from the first moment on. The cache is then as warm as they keep it: a shop
        that starts with an empty cache and all its customers is stuck before anybody has broken anything.
        """
        plan = Plan()
        # A service that accepts a call of the guard and never answers must not hold it for longer than its lease.
        self.shop = LiveShop(settings, keys, port, plan, reloads, lab=True, patience=plan.lease / 3)
        with self.shop.loop.lock:  # the doors are open already
            self.shop.guards[0].on = guard_on
            self.shop.people.set_rate(people)
            self.shop.people.fill_cache()
        self._clock = RealTime(self.shop.loop)
        self._stop = threading.Event()
        self._rounds = threading.Thread(target=self._look, name="guard", daemon=True)
        self._clock.start()
        self._rounds.start()

    def _look(self) -> None:
        while not self._stop.wait(1.0):
            try:
                self.shop.guards[0].round()
            except Exception:  # one round has failed. A guard that is gone is worse than one that missed a second
                LOG.exception("a round of the guard failed, the next one follows")

    def kill_guard(self) -> None:
        """The guard dies. Nothing else notices."""
        self._stop.set()
        self._rounds.join()

    def close(self) -> None:
        """Stop the guard, close the doors, stop the clock."""
        self.kill_guard()
        self.shop.close()
        self._clock.stop()


def env_file(service: Service, keys: Keys) -> str:
    """Addresses and logins for curl. They end with this process, unless the keys came from the environment: then a login
    is good for a day, also at the next process that gets the same keys."""
    shop, now = service.shop, service.shop.now()
    lines = {"SERVER_PID": os.getpid(), "SHOP": f"http://127.0.0.1:{shop.front.port}", "ADMIN": f"http://127.0.0.1:{shop.back.port}/admin",
             "MIA": make_login(keys.login, "mia", now, 86_400, group="member"), "NOOR": make_login(keys.login, "noor", now, 86_400, group="standard"),
             "VIEWER": make_login(keys.admin, "vera", now, 86_400, role="viewer"), "OPERATOR": make_login(keys.admin, "oscar", now, 86_400, role="operator")}
    return "".join(f"{name}={value}\n" for name, value in lines.items())


def start(env: Mapping[str, str], directory: Path) -> Service:
    """Start the service and write the env file, readable only by its owner."""
    keys = Keys.from_env(env)
    service = Service(SMALL_FULL if env.get("SHOP") == "full" else SMALL, keys, int(env.get("PORT", PORT)),
                      people=float(env.get("PEOPLE", PEOPLE)))
    directory.mkdir(exist_ok=True)
    path = directory / "env"
    path.touch(mode=0o600)
    path.chmod(0o600)  # touch leaves the mode of a file that is there already
    path.write_text(env_file(service, keys))
    return service


def main() -> int:
    """Serve until Ctrl-C or a signal."""
    logging.basicConfig(level=logging.INFO, format="%(message)s", stream=sys.stdout)
    stop = threading.Event()
    for number in (signal.SIGINT, signal.SIGTERM):
        signal.signal(number, lambda *_: stop.set())
    service = start(os.environ, Path(__file__).parents[1] / ".run")
    print(f"customers: http://127.0.0.1:{service.shop.front.port}  operators: http://127.0.0.1:{service.shop.back.port}/admin  "
          "logins: .run/env  (Ctrl-C to stop)", flush=True)
    stop.wait()
    service.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
