"""Flyweight pattern: a forest whose trees share their ``TreeType``.

Author: Animesh Kumar Dubey
"""

from structural.flyweight.forest import (
    COORDINATE_BYTES,
    REFERENCE_BYTES,
    Forest,
    MemoryEstimate,
    Tree,
    TreeFactory,
    TreeType,
)

__all__ = [
    "COORDINATE_BYTES",
    "REFERENCE_BYTES",
    "Forest",
    "MemoryEstimate",
    "Tree",
    "TreeFactory",
    "TreeType",
]
