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

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import io
import json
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
            if path.exists():
                for line in path.read_text().splitlines():
                    if line.strip():
                        self._seen.add(json.loads(line)["id"])
            self.stream: TextIO = path.open("a", encoding="utf-8")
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
