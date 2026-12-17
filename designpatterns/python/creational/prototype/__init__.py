"""Prototype pattern: deep-cloning ``Document`` templates and a ``PrototypeRegistry``.

Author: Animesh Kumar Dubey
"""

from creational.prototype.document import (
    Document,
    PrototypeRegistry,
    Section,
    UnknownPrototypeError,
)

__all__ = ["Document", "PrototypeRegistry", "Section", "UnknownPrototypeError"]
