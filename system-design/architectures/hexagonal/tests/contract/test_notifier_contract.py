"""The notifier port's contract, run against both notification adapters.

Every adapter must: deliver a notification, deliver the same id at most once
(the outbox relay may resend after a crash), and turn its own failure into
:class:`NotifierUnavailable` (never another exception the core cannot know).

Author: Animesh Kumar Dubey
"""

import pytest

from bank.adapters.notifiers import JsonlNotifier, RecordingNotifier
from bank.domain.errors import NotifierUnavailable
from bank.domain.model import Notification

pytestmark = pytest.mark.contract


class _FullDisk:
    name = "full"

    def write(self, _):
        raise OSError("No space left on device")

    def flush(self):
        pass


class Harness:
    def __init__(self, notifier, breaks, heals):
        self.notifier, self.breaks, self.heals = notifier, breaks, heals


def recording(_tmp_path):
    n = RecordingNotifier()
    return Harness(n, lambda: setattr(n, "available", False), lambda: setattr(n, "available", True))


def jsonl_file(tmp_path):
    n = JsonlNotifier(tmp_path / "notifications.jsonl")
    good = n.stream
    return Harness(n, lambda: setattr(n, "stream", _FullDisk()), lambda: setattr(n, "stream", good))


def jsonl_stream(_tmp_path):
    n = JsonlNotifier()
    good = n.stream
    return Harness(n, lambda: setattr(n, "stream", _FullDisk()), lambda: setattr(n, "stream", good))


@pytest.fixture(params=[recording, jsonl_file, jsonl_stream], ids=["memory", "jsonl-file", "jsonl-stream"])
def harness(request, tmp_path):
    return request.param(tmp_path)


def note(i):
    return Notification(f"ev{i}", "Alice", "transfer.sent", f"You sent {i}.")


def test_delivers_in_order(harness):
    for i in range(3):
        harness.notifier.send(note(i))
    assert harness.notifier.delivered_ids() == ["ev0", "ev1", "ev2"]


def test_the_same_id_is_delivered_once(harness):
    for _ in range(3):
        harness.notifier.send(note(1))
    assert harness.notifier.delivered_ids() == ["ev1"]


def test_an_outage_raises_notifier_unavailable_and_delivery_resumes_after(harness):
    harness.breaks()
    with pytest.raises(NotifierUnavailable):
        harness.notifier.send(note(1))
    harness.heals()
    harness.notifier.send(note(1))
    assert harness.notifier.delivered_ids() == ["ev1"]


def test_a_line_that_could_not_be_written_is_not_written_later_as_well(tmp_path):
    """Bug: after a real write error Python kept the line in the file's buffer and wrote it again with every retry."""
    resource = pytest.importorskip("resource")  # a file size limit stands in for a full disk; Unix only
    path = tmp_path / "n.jsonl"
    n = JsonlNotifier(path)
    n.send(note(0))
    soft, hard = resource.getrlimit(resource.RLIMIT_FSIZE)
    resource.setrlimit(resource.RLIMIT_FSIZE, (path.stat().st_size + 10, hard))  # room for part of a line only
    try:
        for _ in range(2):
            with pytest.raises(NotifierUnavailable):
                n.send(note(1))
    finally:
        resource.setrlimit(resource.RLIMIT_FSIZE, (soft, hard))
    assert n.delivered_ids() == ["ev0"]  # nothing half written is left either
    n.send(note(1))
    n.send(note(2))
    assert n.delivered_ids() == ["ev0", "ev1", "ev2"]
    n.close()


def test_a_line_torn_by_a_crash_is_cut_off_at_the_next_start(tmp_path):
    """Bug: half a line at the end of the file (killed while writing) made every later start fail."""
    path = tmp_path / "n.jsonl"
    first = JsonlNotifier(path)
    first.send(note(1))
    first.close()
    with path.open("a") as f:
        f.write('{"id": "ev2", "ki')
    second = JsonlNotifier(path)
    second.send(note(2))
    assert second.delivered_ids() == ["ev1", "ev2"]
    second.close()


def test_jsonl_file_remembers_what_it_sent_across_a_restart(tmp_path):
    first = JsonlNotifier(tmp_path / "n.jsonl")
    first.send(note(1))
    first.close()
    second = JsonlNotifier(tmp_path / "n.jsonl")
    second.send(note(1))
    second.send(note(2))
    assert second.delivered_ids() == ["ev1", "ev2"]
    second.close()
