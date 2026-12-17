"""Prototype: make new objects by cloning a configured example.

A ``Document`` holds nested mutable data (a list of tags, a list of sections
that each hold a list of paragraphs, and a metadata dict). ``clone()`` returns
a *deep* copy, so editing the clone never changes the prototype. A
``PrototypeRegistry`` keeps named templates and hands out fresh clones.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import copy
from dataclasses import dataclass, field
from typing import Any


class UnknownPrototypeError(LookupError):
    """Raised when a registry is asked for a name that was never registered."""


@dataclass
class Section:
    """One section of a document: a heading and its paragraphs."""

    heading: str
    paragraphs: list[str] = field(default_factory=list)


@dataclass
class Document:
    """A document template with nested, mutable parts."""

    title: str
    tags: list[str] = field(default_factory=list)
    sections: list[Section] = field(default_factory=list)
    metadata: dict[str, Any] = field(default_factory=dict)

    def clone(self) -> Document:
        """Return an independent deep copy of this document.

        ``copy.deepcopy`` walks every nested list, dict and ``Section`` and
        copies it, so no mutable object is shared between original and clone.
        """
        return copy.deepcopy(self)

    def shallow_clone(self) -> Document:
        """Return a SHALLOW copy. Shown only to demonstrate the classic bug.

        The new ``Document`` shares its ``tags``, ``sections`` and ``metadata``
        objects with the original, so mutating one mutates both. Use
        :meth:`clone` in real code.
        """
        return copy.copy(self)


class PrototypeRegistry:
    """Named prototypes; :meth:`create` always returns a fresh deep clone."""

    def __init__(self) -> None:
        """Create an empty registry."""
        self._prototypes: dict[str, Document] = {}

    def register(self, name: str, prototype: Document) -> None:
        """Store a clone of ``prototype`` under ``name``.

        A clone is stored (not the caller's object) so that later edits the
        caller makes to its own object cannot change the template.
        """
        self._prototypes[name] = prototype.clone()

    def create(self, name: str) -> Document:
        """Return a new deep clone of the prototype called ``name``.

        Raises:
            UnknownPrototypeError: if ``name`` was never registered.
        """
        try:
            prototype = self._prototypes[name]
        except KeyError:
            raise UnknownPrototypeError(f"no prototype named {name!r}") from None
        return prototype.clone()

    def names(self) -> list[str]:
        """Return the registered names in sorted order."""
        return sorted(self._prototypes)


def main() -> None:
    """Demo: deep clones are independent, shallow clones share state, and the registry.

    Run from ``designpatterns/python``::

        python3 -m creational.prototype.document
    """
    print("== Prototype (Document.clone, PrototypeRegistry) ==")
    report = Document(
        title="Weekly report",
        tags=["internal"],
        sections=[Section("Summary", ["All green."])],
        metadata={"owner": "ops"},
    )
    copy_ = report.clone()
    copy_.title = "Weekly report (draft)"
    copy_.tags.append("draft")
    copy_.sections[0].paragraphs.append("One open ticket.")
    print(f"clone and edit the clone -> clone tags {copy_.tags}, paragraphs {copy_.sections[0].paragraphs}")
    print(f"prototype untouched -> tags {report.tags}, paragraphs {report.sections[0].paragraphs}")
    # The classic bug: a shallow copy shares the nested lists with the original.
    shallow = report.shallow_clone()
    shallow.tags.append("oops")
    print(f"shallow_clone().tags.append('oops') -> prototype tags now {report.tags}")
    report.tags.remove("oops")

    registry = PrototypeRegistry()
    registry.register("report", report)
    registry.register("memo", Document("Memo", tags=["short"]))
    # register() stored a clone, so editing our own object later does not change the template.
    report.title = "changed after register"
    a = registry.create("report")
    b = registry.create("report")
    print(f"names() -> {registry.names()}")
    print(f"create('report') twice -> titles {a.title!r}, {b.title!r}; same object: {a is b}")
    try:
        registry.create("invoice")
    except UnknownPrototypeError as exc:
        print(f"create('invoice') -> error: {exc}")


if __name__ == "__main__":
    main()
