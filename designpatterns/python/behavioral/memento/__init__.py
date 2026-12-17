"""Memento pattern: editor snapshots with a bounded undo history."""

from behavioral.memento.editor import Editor, EmptyHistoryError, History, Snapshot

__all__ = ["Editor", "EmptyHistoryError", "History", "Snapshot"]
