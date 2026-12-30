"""The shortest useful program with this package: two servers, one answer, and a death in the middle of it.

``python -m serving.sample``

Author: Animesh Kumar Dubey
"""

from serving.prompts import Text
from serving.settings import USUAL, but
from serving.system import System
from serving.work import Work


class Reader:
    """A customer who reads word by word."""

    def __init__(self):
        self.said, self.end = [], None

    def words(self, number, words):
        """One word more."""
        self.said += words

    def ended(self, end):
        """The end of the answer."""
        self.end = end


def main():
    """Ask, kill the server that answers, and read on."""
    system = System(but(USUAL, servers=2))
    question = "tell me about the sea and write 60 words".split()
    reader = Reader()
    system.gateway.open("mia", Work("", "mia", Text("mia", question), largest=100), reader)
    system.loop.run_until(0.5)
    before = len(reader.said)
    [busy] = [server.name for server in system.fleet.servers() if server.batch]
    system.fleet.kill(busy)
    system.loop.run_until(10)

    undisturbed = Text("mia", question)
    assert reader.said == [undisturbed.write() for _ in range(60)]  # nothing twice, nothing missing
    assert reader.end.moves == 1 and reader.end.server != busy
    print(f"{before} words from {busy}, the other {60 - before} from {reader.end.server}")


if __name__ == "__main__":
    main()
