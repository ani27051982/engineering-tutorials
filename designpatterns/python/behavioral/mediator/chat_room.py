"""Mediator: users talk to a chat room, never to each other.

* ``ChatMediator`` is the *mediator* interface the users depend on.
* ``ChatRoom`` is the *concrete mediator*: it owns the membership list and
  decides who receives what.
* ``User`` is a *colleague*: it knows its name, its room and its own inbox.
  It has no reference to any other user, so users can join and leave without
  anyone else changing.

Behaviour matches ``fixtures/regression/mediator.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Protocol


class MembershipError(LookupError):
    """Raised when a user is (or is not) in the room against the rules."""


class ChatMediator(Protocol):
    """What a ``User`` may ask of its room."""

    def broadcast(self, sender: User, text: str) -> int:
        """Deliver ``text`` to every other member; return how many received it."""
        ...

    def direct(self, sender: User, recipient_name: str, text: str) -> None:
        """Deliver ``text`` to one member only."""
        ...


class User:
    """A chat participant. It only talks to its mediator."""

    def __init__(self, name: str, room: ChatMediator) -> None:
        """Create a user bound to ``room`` (joining is a separate step)."""
        self.name = name
        self._room = room
        self._inbox: list[str] = []

    def send(self, text: str) -> int:
        """Broadcast ``text`` through the room; return how many members received it."""
        return self._room.broadcast(self, text)

    def send_to(self, recipient_name: str, text: str) -> None:
        """Send ``text`` to one member, named rather than referenced."""
        self._room.direct(self, recipient_name, text)

    def receive(self, message: str) -> None:
        """Called by the room to deliver a message. Not for other users."""
        self._inbox.append(message)

    def received(self) -> list[str]:
        """Return a copy of every message delivered to this user, oldest first."""
        return list(self._inbox)


class ChatRoom:
    """The concrete mediator: membership plus delivery rules.

    Members are kept in join order, which is also delivery order. Lookup is by
    name, so two users with the same name cannot both be members.
    """

    def __init__(self) -> None:
        """Create an empty room."""
        self._members: dict[str, User] = {}  # dicts keep insertion (= join) order

    def join(self, user: User) -> None:
        """Add ``user``.

        Raises:
            MembershipError: if a member with that name is already in the room.
        """
        if user.name in self._members:
            raise MembershipError(f"{user.name} is already in the room")
        self._members[user.name] = user

    def leave(self, user: User) -> None:
        """Remove ``user``; it keeps the messages it already received.

        Raises:
            MembershipError: if ``user`` is not a member.
        """
        if self._members.get(user.name) is not user:
            raise MembershipError(f"{user.name} is not in the room")
        del self._members[user.name]

    def members(self) -> list[str]:
        """Return member names in join order."""
        return list(self._members)

    def broadcast(self, sender: User, text: str) -> int:
        """Deliver ``"<sender>: <text>"`` to everyone except the sender.

        Raises:
            MembershipError: if ``sender`` is not a member.
        """
        self._require_member(sender)
        # Iterate over a copy: a receive() that makes someone leave must not
        # change the list we are walking.
        recipients = [u for u in list(self._members.values()) if u is not sender]
        for user in recipients:
            user.receive(f"{sender.name}: {text}")
        return len(recipients)

    def direct(self, sender: User, recipient_name: str, text: str) -> None:
        """Deliver ``"<sender> (direct): <text>"`` to ``recipient_name`` only.

        Raises:
            MembershipError: if the sender or the recipient is not a member.
            ValueError: if the recipient is the sender.
        """
        self._require_member(sender)
        recipient = self._members.get(recipient_name)
        if recipient is None:
            raise MembershipError(f"{recipient_name} is not in the room")
        if recipient is sender:
            raise ValueError("cannot send a direct message to yourself")
        recipient.receive(f"{sender.name} (direct): {text}")

    def _require_member(self, user: User) -> None:
        # Compare identity, not just the name: an outsider who happens to
        # share a member's name must not be able to speak for that member.
        if self._members.get(user.name) is not user:
            raise MembershipError(f"{user.name} is not in the room")


def main() -> None:
    """Demo: users broadcast and send direct messages through a room, join and leave.

    Run from ``designpatterns/python``::

        python3 -m behavioral.mediator.chat_room
    """
    print("== Mediator (chat room) ==")
    room = ChatRoom()
    ana, ben, cy = User("ana", room), User("ben", room), User("cy", room)
    for user in (ana, ben, cy):
        room.join(user)
    print(f"members -> {room.members()}")
    print(f"ana.send('hi all') -> delivered to {ana.send('hi all')}")
    ben.send_to("cy", "lunch?")
    print(f"ben.send_to('cy', 'lunch?') -> cy inbox {cy.received()}")
    room.leave(ana)
    print(f"ana leaves; ben.send('bye ana') -> delivered to {ben.send('bye ana')}; cy got {cy.received()[-1]!r}")
    try:
        ana.send("still here?")
    except MembershipError as exc:
        print(f"ana.send after leaving -> error: {exc}")
    # An impostor with a member's name cannot speak for that member.
    impostor = User("ben", room)
    try:
        room.join(impostor)
    except MembershipError as exc:
        print(f"join a second 'ben' -> error: {exc}")
    try:
        ben.send_to("ben", "note to self")
    except ValueError as exc:
        print(f"ben.send_to('ben', ...) -> error: {exc}")


if __name__ == "__main__":
    main()
