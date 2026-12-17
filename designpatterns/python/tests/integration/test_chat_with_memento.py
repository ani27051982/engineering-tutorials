"""Integration: chat messages composed in the memento Editor and sent through the mediator.

* A user drafts a message, saves snapshots, undoes a typo through ``History``
  and sends the corrected text through the ``ChatRoom``.
* A compose box clears itself after sending. When the room rejects the
  message, the draft is restored from the snapshot taken just before.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.mediator import ChatRoom, MembershipError, User
from behavioral.memento import Editor, History, Snapshot

pytestmark = pytest.mark.integration


class ComposeBox:
    """A user's message box: editing with undo, then send-and-clear."""

    def __init__(self, user: User) -> None:
        self.user = user
        self.editor = Editor()
        self.history = History[Snapshot](10)

    def checkpoint(self) -> None:
        self.history.push(self.editor.save())

    def undo(self) -> None:
        self.editor.restore(self.history.pop())

    def send_to(self, recipient: str) -> None:
        before_send = self.editor.save()
        text = self.editor.text()
        self.editor.move_to(len(text))
        self.editor.backspace(len(text))  # clear the box, as chat apps do
        try:
            self.user.send_to(recipient, text)
        except MembershipError:
            self.editor.restore(before_send)  # the draft is not lost
            raise


def make_room() -> tuple[ChatRoom, User, User]:
    room = ChatRoom()
    alice, bob = User("alice", room), User("bob", room)
    room.join(alice)
    room.join(bob)
    return room, alice, bob


def test_undo_a_typo_then_broadcast_the_corrected_draft() -> None:
    _, alice, bob = make_room()
    box = ComposeBox(alice)
    box.editor.type("Meeting at ")
    box.checkpoint()
    box.editor.type("13:00 sharp")  # wrong time
    box.undo()
    box.editor.type("14:00")
    assert alice.send(box.editor.text()) == 1
    assert bob.received() == ["alice: Meeting at 14:00"]


def test_rejected_direct_message_restores_the_draft() -> None:
    _, alice, bob = make_room()
    box = ComposeBox(alice)
    box.editor.type("see you soon")
    with pytest.raises(MembershipError):
        box.send_to("carol")  # carol is not in the room
    assert box.editor.text() == "see you soon"
    assert box.editor.cursor() == len("see you soon")
    box.send_to("bob")
    assert bob.received() == ["alice (direct): see you soon"]
    assert box.editor.text() == ""


def test_recipient_leaving_mid_conversation_keeps_the_draft() -> None:
    room, alice, bob = make_room()
    box = ComposeBox(alice)
    box.editor.type("first")
    box.send_to("bob")
    room.leave(bob)
    box.editor.type("second")
    with pytest.raises(MembershipError):
        box.send_to("bob")
    assert box.editor.text() == "second"
    assert bob.received() == ["alice (direct): first"]
