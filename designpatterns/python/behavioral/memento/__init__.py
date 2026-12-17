"""Memento pattern: editor snapshots with a bounded undo history.

Author: Animesh Kumar Dubey
"""

from behavioral.memento.editor import Editor, EmptyHistoryError, History, Snapshot

__all__ = ["Editor", "EmptyHistoryError", "History", "Snapshot"]
