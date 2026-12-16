"""Prototype pattern: deep-cloning ``Document`` templates and a ``PrototypeRegistry``."""

from creational.prototype.document import (
    Document,
    PrototypeRegistry,
    Section,
    UnknownPrototypeError,
)

__all__ = ["Document", "PrototypeRegistry", "Section", "UnknownPrototypeError"]
