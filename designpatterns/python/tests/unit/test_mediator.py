"""Unit tests for the Mediator pattern (behavioral/mediator).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.mediator import ChatRoom, MembershipError, User

pytestmark = pytest.mark.unit


def room_with(*names: str) -> tuple[ChatRoom, dict[str, User]]:
    room = ChatRoom()
    users = {n: User(n, room) for n in names}
    for user in users.values():
        room.join(user)
    return room, users


def test_broadcast_reaches_everyone_but_the_sender() -> None:
    _, u = room_with("alice", "bob", "carol")
    assert u["alice"].send("hi") == 2
    assert u["alice"].received() == []
    assert u["bob"].received() == ["alice: hi"]
    assert u["carol"].received() == ["alice: hi"]


def test_direct_message_reaches_only_the_recipient() -> None:
    _, u = room_with("alice", "bob", "carol")
    assert u["alice"].send_to("bob", "psst") is None
    assert u["bob"].received() == ["alice (direct): psst"]
    assert u["carol"].received() == []


def test_join_twice_and_leave_twice_are_errors() -> None:
    room, u = room_with("alice")
    with pytest.raises(MembershipError):
        room.join(u["alice"])
    with pytest.raises(MembershipError):
        room.join(User("alice", room))  # same name, different user
    room.leave(u["alice"])
    with pytest.raises(MembershipError):
        room.leave(u["alice"])


def test_outsider_cannot_send_or_receive_direct() -> None:
    room, u = room_with("alice")
    mallory = User("mallory", room)
    with pytest.raises(MembershipError):
        mallory.send("spam")
    with pytest.raises(MembershipError):
        mallory.send_to("alice", "spam")
    with pytest.raises(MembershipError):
        u["alice"].send_to("mallory", "hello?")
    assert u["alice"].received() == []


def test_impostor_with_a_members_name_cannot_speak_for_them() -> None:
    room, u = room_with("alice", "bob")
    impostor = User("alice", room)
    with pytest.raises(MembershipError):
        impostor.send("I am alice")
    with pytest.raises(MembershipError):
        room.leave(impostor)
    assert u["bob"].received() == []


def test_direct_message_to_yourself_is_rejected() -> None:
    _, u = room_with("alice")
    with pytest.raises(ValueError):
        u["alice"].send_to("alice", "note")


def test_left_user_keeps_history_and_rejoins_at_the_end() -> None:
    room, u = room_with("alice", "bob", "carol")
    u["bob"].send("one")
    room.leave(u["alice"])
    u["bob"].send("two")
    room.join(u["alice"])
    assert room.members() == ["bob", "carol", "alice"]
    u["bob"].send("three")
    assert u["alice"].received() == ["bob: one", "bob: three"]


def test_received_returns_a_copy() -> None:
    _, u = room_with("alice", "bob")
    u["alice"].send("x")
    u["bob"].received().clear()
    assert u["bob"].received() == ["alice: x"]


def test_member_leaving_during_delivery_does_not_break_broadcast() -> None:
    room = ChatRoom()

    class Quitter(User):
        def receive(self, message: str) -> None:
            super().receive(message)
            room.leave(self)

    alice, quitter, carol = User("alice", room), Quitter("q", room), User("carol", room)
    for user in (alice, quitter, carol):
        room.join(user)
    assert alice.send("bye") == 2
    assert carol.received() == ["alice: bye"]
    assert room.members() == ["alice", "carol"]
