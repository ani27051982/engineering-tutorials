"""Named regressions for chain of responsibility, iterator, mediator and memento.

Each test name states the bug it guards against. Kept apart from
``test_bug_regressions.py`` so each lesson group owns its own file.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.chainofresponsibility import REJECTED, default_chain
from behavioral.iterator import PagedSongApi, PaginatedIterator, Playlist, ReverseIterator, Song
from behavioral.mediator import ChatRoom, User
from behavioral.memento import Editor, History, Snapshot

pytestmark = pytest.mark.regression


def test_chain_limit_is_inclusive_so_exact_limit_is_not_escalated() -> None:
    """Bug: ``amount < limit`` sent exactly 1,000.00 to the manager."""
    assert default_chain().approve(100_000).approved_by == "TeamLead"
    assert default_chain().approve(500_000).approved_by == "Manager"


def test_chain_rejection_still_reports_every_handler_walked() -> None:
    """Bug: the end of the chain returned a fresh, empty path when rejecting."""
    result = default_chain().approve(10**9)
    assert result.approved_by == REJECTED
    assert list(result.path) == ["TeamLead", "Manager", "Director"]


def test_filter_has_next_must_not_consume_a_match() -> None:
    """Bug: ``has_next`` pulled the next match from the source and dropped it."""
    playlist = Playlist()
    for title in ("A", "B", "C"):
        playlist.add(title, "rock")
    it = playlist.genre_iterator("rock")
    seen = []
    while it.has_next() and it.has_next():
        seen.append(it.next().title)
    assert seen == ["A", "B", "C"]


def test_reverse_iterator_must_include_the_first_element() -> None:
    """Bug: stopping at ``pos > 0`` instead of ``pos >= 0`` skipped index 0."""
    assert list(ReverseIterator(["first", "second"])) == ["second", "first"]


def test_paginated_iterator_must_not_fetch_eagerly_or_past_the_end() -> None:
    """Bug: loading every page in the constructor, or asking for one more empty page."""
    api = PagedSongApi([Song(str(i), "pop") for i in range(4)], 2)
    it = PaginatedIterator(api)
    assert api.fetch_count() == 0
    assert len(list(it)) == 4
    assert not it.has_next()
    assert api.fetch_count() == 2


def test_broadcast_must_not_echo_to_the_sender() -> None:
    """Bug: looping over every member delivered the sender's own message back to it."""
    room = ChatRoom()
    alice, bob = User("alice", room), User("bob", room)
    room.join(alice)
    room.join(bob)
    assert alice.send("hi") == 1
    assert alice.received() == []


def test_history_overflow_drops_the_oldest_not_the_newest() -> None:
    """Bug: refusing (or overwriting the top) when full lost the most recent save."""
    editor, history = Editor(), History[Snapshot](2)
    for word in ("one ", "two ", "three"):
        editor.type(word)
        history.push(editor.save())
    editor.type("!")
    editor.restore(history.pop())
    assert editor.text() == "one two three"


def test_snapshot_must_not_change_when_the_editor_changes() -> None:
    """Bug: a snapshot that kept a reference to a mutable buffer saw later edits."""
    editor = Editor()
    editor.type("draft")
    snap = editor.save()
    editor.backspace(5)
    editor.type("rewritten")
    editor.restore(snap)
    assert (editor.text(), editor.cursor()) == ("draft", 5)
