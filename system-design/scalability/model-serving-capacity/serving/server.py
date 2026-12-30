"""``make run``: the whole system on real ports and in real time, small enough to fill it by hand.

A server here holds 6,000 tokens instead of 60,000 and starts in twelve seconds instead of four minutes. Two are up, and
the autoscaler may go to four.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import contextlib
import logging
import logging.handlers
import os
import queue
import signal
import sys
import threading
import time
from collections.abc import Mapping
from dataclasses import replace
from pathlib import Path
from typing import IO

from serving.keys import Keys, make_login
from serving.live import LiveSystem
from serving.loop import RealTime
from serving.settings import LARGE, SMALL, Limits, Routing, Scaling, Settings

#: The port of ``make run`` and ``make run-all``.
PORT = 18160
TINY = Settings(
    model=replace(LARGE, memory=6_000, machine=3.0, weights=6.0, warm_up=3.0),
    small=replace(SMALL, memory=12_000, machine=2.0, weights=2.0, warm_up=1.0),
    servers=2,
    small_servers=1,
    largest=1_000,
    limits=Limits(tokens=60_000, running=20),
    routing=Routing(age=0.5, smaller_after=1.0),
    scaling=Scaling(target=4.0, spare=0, most=4, every=2.0, calm=30.0),
)


class Service:
    """A :class:`~serving.live.LiveSystem` that lives in real time."""

    def __init__(self, settings: Settings, keys: Keys, port: int = 0) -> None:
        """Everything runs when this returns."""
        # The clock begins at the time of day. If it began at 0 in each process, a login that has ended would be good again
        # after a restart.
        self.system = LiveSystem(settings, keys, port, lab=True, now=time.time())
        self._clock = RealTime(self.system.loop)
        self._clock.start()

    def close(self) -> None:
        """Stop the clock, and then close the doors: the clock retires servers, and closes theirs."""
        self._clock.stop()
        self.system.close()


class Log(logging.handlers.QueueHandler):
    """Writes the log on a thread of its own.

    A service says what it has done while it holds the one lock. If it wrote that into a pipe that nobody reads, like in
    ``make run | less``, the pipe would fill up and everything would stand still. Now only this thread does. What is more
    than ``most`` lines behind is lost: for bills there is the usage log.
    """

    def __init__(self, out: IO[str], most: int = 10_000) -> None:
        """``out`` is where the lines go."""
        super().__init__(queue.Queue(most))
        self._out = logging.StreamHandler(out)
        self._thread = threading.Thread(target=self._write, name="log", daemon=True)
        self._thread.start()

    def enqueue(self, record: logging.LogRecord) -> None:
        """Never waits."""
        with contextlib.suppress(queue.Full):
            self.queue.put_nowait(record)

    def _write(self) -> None:
        while (record := self.queue.get()) is not None:
            self._out.handle(record)

    def finish(self, seconds: float) -> bool:
        """Write what still waits. False if nobody has read it after so many real seconds."""
        with contextlib.suppress(queue.Full):
            self.queue.put(None, timeout=seconds)
        self._thread.join(seconds)
        return not self._thread.is_alive()


def env_file(service: Service, keys: Keys) -> str:
    """Addresses and logins for curl. They end with this process, unless the keys came from the environment: then a login
    is good for a day, also at the next process that gets the same keys."""
    system, now = service.system, service.system.now()
    lines = {
        "SERVER_PID": os.getpid(),
        "API": f"http://127.0.0.1:{system.front.port}",
        "ADMIN": f"http://127.0.0.1:{system.back.port}/admin",
        "MIA": make_login(keys.login, "mia", now, 86_400, kind="chat"),
        "NOOR": make_login(keys.login, "noor", now, 86_400, kind="chat"),
        "NIGHT": make_login(keys.login, "night-jobs", now, 86_400, kind="job"),
        "VIEWER": make_login(keys.admin, "vera", now, 86_400, role="viewer"),
        "OPERATOR": make_login(keys.admin, "oscar", now, 86_400, role="operator"),
    }
    return "".join(f"{name}={value}\n" for name, value in lines.items())


def start(env: Mapping[str, str], directory: Path) -> Service:
    """Start the service and write the env file, readable only by its owner."""
    keys = Keys.from_env(env)
    service = Service(TINY, keys, int(env.get("PORT", PORT)))
    directory.mkdir(exist_ok=True)
    path = directory / "env"
    path.touch(mode=0o600)
    path.chmod(0o600)  # touch leaves the mode of a file that is there already
    path.write_text(env_file(service, keys))
    return service


def main() -> int:
    """Serve until Ctrl-C or a signal."""
    log = Log(sys.stdout)
    logging.basicConfig(level=logging.INFO, format="%(message)s", handlers=[log])
    stop: queue.SimpleQueue[int] = queue.SimpleQueue()  # its put() may interrupt itself, the set() of an Event may not
    for number in (signal.SIGINT, signal.SIGTERM):
        signal.signal(number, lambda number, _: stop.put(number))
    service = start(os.environ, Path(__file__).parents[1] / ".run")
    # Through the log: if two threads used the output, this one could end up behind the other, which nobody reads.
    log.handle(logging.makeLogRecord({"msg": (
        f"customers: http://127.0.0.1:{service.system.front.port}/v1/answers  operators: http://127.0.0.1:{service.system.back.port}/admin  "
        "logins: .run/env  (Ctrl-C to stop)")}))
    stop.get()
    service.close()
    if not log.finish(2.0):
        os._exit(0)  # its thread still holds the output, and an ordinary end would wait for that
    return 0


if __name__ == "__main__":
    sys.exit(main())
