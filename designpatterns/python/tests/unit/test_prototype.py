"""Unit tests for the Prototype pattern (creational/prototype).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from creational.prototype import Document, PrototypeRegistry, Section, UnknownPrototypeError

pytestmark = pytest.mark.unit


def make_report() -> Document:
    return Document(
        title="Monthly report",
        tags=["finance"],
        sections=[Section("Summary", ["Revenue grew."])],
        metadata={"owner": "ops", "reviewers": ["kim"]},
    )


def test_clone_is_equal_but_not_identical() -> None:
    original = make_report()
    clone = original.clone()
    assert clone == original
    assert clone is not original


def test_mutating_the_clone_leaves_the_original_untouched() -> None:
    original = make_report()
    clone = original.clone()

    clone.title = "Copy"
    clone.tags.append("draft")
    clone.sections[0].paragraphs.append("Costs fell.")
    clone.sections.append(Section("Appendix"))
    clone.metadata["reviewers"].append("lee")

    assert original == make_report()


def test_shallow_clone_shares_nested_data() -> None:
    # The bug the deep clone prevents, shown on purpose.
    original = make_report()
    shallow = original.shallow_clone()
    shallow.tags.append("draft")
    assert original.tags == ["finance", "draft"]


def test_registry_hands_out_independent_clones() -> None:
    registry = PrototypeRegistry()
    registry.register("report", make_report())
    first = registry.create("report")
    first.tags.append("changed")
    second = registry.create("report")
    assert second.tags == ["finance"]


def test_registry_is_isolated_from_later_edits_to_the_registered_object() -> None:
    registry = PrototypeRegistry()
    template = make_report()
    registry.register("report", template)
    template.title = "edited after registering"
    assert registry.create("report").title == "Monthly report"


def test_registry_unknown_name_raises() -> None:
    with pytest.raises(UnknownPrototypeError):
        PrototypeRegistry().create("missing")


def test_registry_names_are_sorted() -> None:
    registry = PrototypeRegistry()
    registry.register("memo", Document("Memo"))
    registry.register("invoice", Document("Invoice"))
    assert registry.names() == ["invoice", "memo"]
