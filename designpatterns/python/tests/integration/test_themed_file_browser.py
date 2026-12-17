"""Integration: Composite + Abstract Factory + Observer in a themed file browser.

A file tree (Composite) is shown as widgets made by one theme factory
(Abstract Factory): one checkbox per text file and an "Open" button. When a
"theme.changed" event arrives on the EventBus (Observer), the browser swaps
its factory and redraws; no widget of the old theme survives.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.observer import CallbackSubscriber, EventBus
from creational.abstractfactory import WidgetFactory, factory_for
from structural.composite import Directory, File

pytestmark = pytest.mark.integration


class FileBrowser:
    """Renders text files of a tree as checkboxes with the current theme."""

    def __init__(self, root: Directory, factory: WidgetFactory) -> None:
        self.root, self.factory = root, factory
        self.selected: set[str] = set()

    def on_theme_changed(self, _topic: str, theme: Any) -> None:
        self.factory = factory_for(str(theme))

    def render(self) -> list[str]:
        boxes = [self.factory.create_checkbox(p, p in self.selected) for p in self.root.find_by_extension("txt")]
        header = self.factory.create_button(f"Open ({self.root.file_count()} files, {self.root.size()} B)")
        return [header.render(), *(b.render() for b in boxes)]


def build_tree() -> Directory:
    root, notes = Directory("home"), Directory("notes")
    notes.add(File("todo.txt", 12))
    notes.add(File("ideas.md", 30))
    root.add(notes)
    root.add(File("plan.txt", 8))
    return root


def test_browser_follows_theme_events() -> None:
    bus = EventBus()
    browser = FileBrowser(build_tree(), factory_for("light"))
    browser.selected.add("home/plan.txt")
    bus.subscribe(CallbackSubscriber("browser", browser.on_theme_changed), "theme.changed")

    assert browser.render() == [
        "[Light Button: Open (3 files, 50 B)]",
        "[Light Checkbox: _ home/notes/todo.txt]",
        "[Light Checkbox: x home/plan.txt]",
    ]
    bus.publish("theme.changed", "Dark")
    lines = browser.render()
    assert all(line.startswith("[Dark ") for line in lines)
    assert lines[2] == "[Dark Checkbox: x home/plan.txt]"


def test_unknown_theme_event_reaches_the_publisher_and_keeps_the_old_theme() -> None:
    bus = EventBus()
    browser = FileBrowser(build_tree(), factory_for("dark"))
    bus.subscribe(CallbackSubscriber("browser", browser.on_theme_changed), "theme.changed")
    with pytest.raises(LookupError):
        bus.publish("theme.changed", "neon")
    assert browser.render()[0].startswith("[Dark Button")
