"""Composite pattern: files and directories behind one ``Node`` interface."""

from structural.composite.filesystem import Directory, File, Node, TreeError

__all__ = ["Directory", "File", "Node", "TreeError"]
