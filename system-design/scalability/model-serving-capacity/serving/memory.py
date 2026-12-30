"""The prompt memory of one server: what is held, what is shared, and what is only kept because there is room.

Three kinds of tokens lie in it:

* **private** ones: the unfinished block of a prompt, a prompt that is still being read, the words written so far;
* **shared** blocks that at least one request in the batch uses now. Ten requests with the same beginning hold it once;
* **kept** blocks that nobody uses. The next request that begins this way need not read them. They are the first to go
  when somebody needs the room, those that were not used for the longest time first.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import OrderedDict
from typing import Any

from serving.prompts import Prompt
from serving.settings import BLOCK


class Memory:
    """``limit`` tokens. ``private + BLOCK * len(blocks)`` is never above it."""

    def __init__(self, limit: int) -> None:
        """Empty."""
        self.limit = limit
        self.private = 0
        self.blocks: dict[Any, int] = {}  #: name to how many requests use the block now
        self._kept: OrderedDict[Any, None] = OrderedDict()  # those with 0 users, the one to throw away first in front
        self.evicted = 0
        self.peak = 0

    @property
    def used(self) -> int:
        """Tokens that lie in the memory, the kept ones included."""
        return self.private + BLOCK * len(self.blocks)

    @property
    def held(self) -> int:
        """Tokens that somebody needs now."""
        return self.private + BLOCK * (len(self.blocks) - len(self._kept))

    @property
    def free(self) -> int:
        """Tokens that a request could have: empty places, and kept blocks that would go."""
        return self.limit - self.held

    def known(self, prompt: Prompt, blocks: int) -> int:
        """How many of the first ``blocks`` blocks lie here, without a gap."""
        return next((n for n, name in enumerate(prompt.names(blocks)) if name not in self.blocks), blocks)

    def cost(self, prompt: Prompt, tokens: int, known: int) -> int:
        """What ``free`` goes down by if this request comes in. A kept block that it uses can no longer be thrown away."""
        woken = sum(map(self._kept.__contains__, prompt.names(known)))
        return tokens - (known - woken) * BLOCK

    def use(self, prompt: Prompt, first: int, last: int) -> None:
        """One more user for the blocks ``first`` up to ``last``, which must be here."""
        for name in prompt.names(last)[first:]:
            if not self.blocks[name]:
                del self._kept[name]
            self.blocks[name] += 1

    def grow(self, tokens: int) -> None:
        """So many more private tokens. The caller has looked at ``free`` before."""
        self.private += tokens
        used = self.used
        while used > self.limit:
            name, _ = self._kept.popitem(last=False)
            del self.blocks[name]
            self.evicted += 1
            used -= BLOCK
        if used > self.peak:
            self.peak = used

    def publish(self, prompt: Prompt, first: int, last: int) -> None:
        """Private tokens become blocks with a name. If somebody else has read the same at the same time, one copy goes."""
        for n, name in enumerate(prompt.names(last)[first:], first):
            self.private -= BLOCK
            if name in self.blocks:
                self.use(prompt, n, n + 1)
            else:
                self.blocks[name] = 1

    def leave(self, prompt: Prompt, blocks: int, private: int) -> None:
        """A request goes. Its private tokens are gone, its blocks are kept for as long as there is room."""
        self.private -= private
        # From the last block to the first: a beginning is worth something without its end, but not the other way round.
        for name in reversed(prompt.names(blocks)):
            self.blocks[name] -= 1
            if not self.blocks[name]:
                self._kept[name] = None
