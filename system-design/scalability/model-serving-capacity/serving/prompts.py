"""Prompts and answers as tokens: one word is one token here.

A prompt has to say two things. How long it is, and which of its blocks somebody may have read before. A block has a
name that is made from its own words *and everything before it*, so two prompts share exactly the beginning that they
have in common. The name also holds the customer. That is what keeps customers apart: the same words from another
customer have other names, and nobody can find out from a quick answer what somebody else has asked. Only a beginning
that the operators have published is shared by all.

:class:`Text` is a prompt with real words, for the service and most tests. :class:`Drawn` has only a length and names,
for simulations with a million requests. The servers treat them alike.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import re
from collections.abc import Sequence
from copy import copy
from typing import Any

from serving.settings import BLOCK

_WRITE = re.compile(r"write (\d{1,6}) words$")
#: What the pretended model can say. The length is a prime number, so that short circles are unlikely.
VOCABULARY = tuple(a + b for a in ("ba", "de", "fi", "go", "hu", "ka", "le", "mi", "no", "pu", "ra")
                   for b in ("la", "me", "ni", "ro", "su", "ta", "ve", "xi", "yo", "zu", "ma"))[:113]


def split(text: str) -> list[str]:
    """Text to tokens. A real tokenizer cuts words into pieces, about four tokens for three English words."""
    return text.split()


class Text:
    """Real words. The next word of the answer depends on every word before it, and on nothing else.

    So a server that goes on with somebody else's answer writes the right words only if it was given all words so far,
    each once and in order. A real model that picks its words at random would go on in another way, just as well.
    """

    speaks = True

    def __init__(self, owner: str, words: Sequence[str], public: int = 0) -> None:
        """The first ``public`` words are a published beginning; the rest belongs to ``owner``."""
        self.words = list(words)
        self.owner = owner
        self.public = public
        self.asked = len(self.words)  # tokens of the prompt itself, without the answer
        self._names: list[str] = []
        self._voice = hashlib.sha256("\n".join(self.words).encode())
        self._chance = self._voice.digest()  # see length()
        self._voice.update(b"\n")

    def copy(self) -> Text:
        """The same words, for somebody who will add others."""
        other = copy(self)  # nothing is hashed a second time: a long prompt has a hundred thousand words
        other.words, other._names, other._voice = list(self.words), list(self._names), self._voice.copy()
        return other

    def length(self) -> int:
        """How many words the model will write. Nobody knows this before it has happened, and no other part may ask."""
        found = _WRITE.search(" ".join(self.words[self.asked - 3:self.asked]))
        if found:
            return max(1, int(found[1]))
        return 20 + int.from_bytes(self._chance[:4]) % 281

    def write(self) -> str:
        """The next word, which is then a part of the text."""
        word = VOCABULARY[int.from_bytes(self._voice.digest()[:4]) % len(VOCABULARY)]
        self.add(word)
        return word

    def add(self, word: str) -> None:
        """A word that has been written, here or at another server."""
        self.words.append(word)
        self._voice.update(word.encode() + b"\n")

    def name(self, block: int) -> str:
        """The name of a full block."""
        while len(self._names) <= block:
            n = len(self._names)
            inside = "\n".join(self.words[n * BLOCK:(n + 1) * BLOCK])
            owner = "" if (n + 1) * BLOCK <= self.public else self.owner
            before = self._names[-1] if self._names else ""
            self._names.append(hashlib.sha256(f"{owner}\0{before}\0{inside}".encode()).hexdigest()[:24])
        return self._names[block]

    def names(self, blocks: int) -> list[str]:
        """The names of the first ``blocks`` full blocks."""
        if blocks:
            self.name(blocks - 1)
        return self._names[:blocks]


class Drawn:
    """A prompt without words: ``shared`` blocks that have the name ``beginning``, and then its own."""

    speaks = False
    __slots__ = ("asked", "beginning", "own", "shared", "_length", "_names")

    def __init__(self, tokens: int, length: int, own: Any, beginning: Any = None, shared: int = 0) -> None:
        """``length`` is what the model will write. ``own`` is one name for the whole conversation: the next question
        of the same chat begins with everything that was said before."""
        self.asked = tokens
        self._length = length
        self.own = own
        self.beginning = beginning
        self.shared = shared
        self._names: list[Any] = []

    def copy(self) -> Drawn:
        """Nothing in it ever changes."""
        return self

    def length(self) -> int:
        """How many words the model will write."""
        return self._length

    def name(self, block: int) -> Any:
        """The name of a full block."""
        return (self.beginning, block) if block < self.shared else (self.own, block)

    def names(self, blocks: int) -> list[Any]:
        """The names of the first ``blocks`` full blocks."""
        names, first = self._names, len(self._names)
        if first < blocks:
            shared = max(first, min(self.shared, blocks))
            names += [(self.beginning, n) for n in range(first, shared)]
            names += [(self.own, n) for n in range(shared, blocks)]
        return names[:blocks]


Prompt = Text | Drawn
