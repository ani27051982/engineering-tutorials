"""Two adapters behind the ``Notifier`` port.

* :class:`RecordingNotifier` keeps notifications in a list (an in-app inbox,
  and what tests read).
* :class:`JsonlNotifier` appends one JSON line per notification to a text
  stream or file, the shape of a webhook or an email queue that another
  process consumes.

Both must pass ``tests/contract/test_notifier_contract.py``: deliver in
order, deliver each notification id **at most once** (the outbox may resend
after a crash between "sent" and "marked as sent"), and turn their own
failure into :class:`NotifierUnavailable` so the event stays in the outbox.
A failure must leave nothing behind: a line that sits half written in a
file, or whole in a buffer, would come out next to its own retry.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import io
import json
import os
import threading
from pathlib import Path
from typing import TextIO

from bank.domain.errors import NotifierUnavailable
from bank.domain.model import Notification


class RecordingNotifier:
    """In-memory notifier. ``available = False`` simulates an outage."""

    kind = "memory"

    def __init__(self) -> None:
        self.delivered: list[Notification] = []
        self.available = True
        self._seen: set[str] = set()
        self._lock = threading.Lock()

    def send(self, notification: Notification) -> None:
        """Deliver once per id; raise NotifierUnavailable during an outage."""
        with self._lock:
            if not self.available:
                raise NotifierUnavailable("inbox offline")
            if notification.id in self._seen:
                return
            self._seen.add(notification.id)
            self.delivered.append(notification)

    def delivered_ids(self) -> list[str]:
        """Ids delivered, in order."""
        with self._lock:
            return [n.id for n in self.delivered]


class _LineFile:
    """An append-only text file on which a write puts down the whole text or nothing.

    Python's own text files keep what they could not write in a buffer and write it later, together with
    the retry. This one has no buffer, and cuts off what a failed write left in the file.
    """

    def __init__(self, path: Path) -> None:
        self.name = str(path)
        self._raw = path.open("ab", buffering=0)
        self._size = path.stat().st_size
        self._torn = False

    def write(self, text: str) -> None:
        self._cut()
        self._size = self._raw.seek(0, os.SEEK_END)
        data = memoryview(text.encode())
        self._torn = True
        try:
            while data:
                data = data[self._raw.write(data):]
        except OSError:
            self._cut()  # if even that fails, the next write tries again first
            raise
        self._torn = False

    def _cut(self) -> None:
        """Remove what a failed write left behind."""
        if self._torn:
            os.truncate(self.name, self._size)
            self._torn = False

    def flush(self) -> None:
        """Nothing is buffered."""

    def close(self) -> None:
        self._raw.close()


class JsonlNotifier:
    """Appends JSON lines to a stream (or a file path). Ids already in the file are not written again."""

    kind = "jsonl"

    def __init__(self, target: str | Path | TextIO | None = None) -> None:
        """``target``: a path (appended to, and read at start for ids already sent) or a text stream."""
        self._lock = threading.Lock()
        self._seen: set[str] = set()
        if target is None:
            target = io.StringIO()
        if isinstance(target, (str, Path)):
            path = Path(target)
            path.parent.mkdir(parents=True, exist_ok=True)
            if path.exists():
                content = path.read_bytes()
                whole = content[:content.rfind(b"\n") + 1]
                if len(whole) < len(content):  # a crash in the middle of a line; the outbox still has that event
                    os.truncate(path, len(whole))
                for line in whole.decode().splitlines():
                    if line.strip():
                        self._seen.add(json.loads(line)["id"])
            self.stream: TextIO | _LineFile = _LineFile(path)
        else:
            self.stream = target

    def send(self, notification: Notification) -> None:
        """Write one line once per id; an OSError from the stream becomes NotifierUnavailable."""
        line = json.dumps({"id": notification.id, "to": notification.recipient, "kind": notification.kind,
                           "text": notification.text}, sort_keys=True)
        with self._lock:
            if notification.id in self._seen:
                return
            try:
                self.stream.write(line + "\n")
                self.stream.flush()
            except (OSError, ValueError) as err:
                raise NotifierUnavailable(f"cannot write notification: {err}") from err
            self._seen.add(notification.id)

    def delivered_ids(self) -> list[str]:
        """Ids written, in order (read back from the stream when it can be read)."""
        with self._lock:
            if isinstance(self.stream, io.StringIO):
                text = self.stream.getvalue()
            else:
                text = Path(self.stream.name).read_text()
        return [json.loads(line)["id"] for line in text.splitlines() if line.strip()]

    def close(self) -> None:
        """Close the stream."""
        self.stream.close()
