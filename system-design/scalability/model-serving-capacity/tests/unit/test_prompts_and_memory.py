"""Unit: names of blocks, the pretended model, and the prompt memory.

Author: Animesh Kumar Dubey
"""

import random
from collections import Counter

import pytest

from serving.memory import Memory
from serving.prompts import VOCABULARY, Drawn, Text, split
from serving.settings import BLOCK

pytestmark = pytest.mark.unit

LONG = [f"w{n}" for n in range(350)]


def names(prompt, blocks=3):
    return [prompt.name(n) for n in range(blocks)]


def test_two_prompts_share_exactly_the_blocks_before_the_first_difference():
    other = list(LONG)
    other[150] = "different"
    a, b = names(Text("mia", LONG)), names(Text("mia", other))
    assert a[0] == b[0] and a[1] != b[1] and a[2] != b[2]  # the third block has the same words, and another past


def test_the_same_words_of_another_customer_have_other_names():
    assert not set(names(Text("mia", LONG))) & set(names(Text("noor", LONG)))


def test_only_whole_blocks_of_a_published_beginning_are_shared():
    mia, noor = names(Text("mia", LONG, public=250)), names(Text("noor", LONG, public=250))
    assert mia[:2] == noor[:2] and mia[2] != noor[2]


def test_a_name_cannot_be_forged_by_moving_words_between_owner_and_text():
    assert names(Text("mia", LONG), 1) != names(Text("mia\0", LONG), 1)


def test_the_next_word_depends_on_all_words_before_and_not_on_who_wrote_them():
    question = "what about the sea write 9 words".split()
    alone = Text("mia", question)
    said = [alone.write() for _ in range(9)]
    moved = Text("mia", question)
    for word in said[:4]:
        moved.add(word)
    assert [moved.write() for _ in range(5)] == said[4:]
    hole = Text("mia", question)
    for word in (*said[:2], said[3]):
        hole.add(word)
    assert [hole.write() for _ in range(5)] != said[4:]


def test_the_model_ends_when_it_likes_or_when_it_is_told_to():
    assert Text("mia", split("a b write 7 words")).length() == 7
    assert Text("mia", split("write 0 words")).length() == 1
    lengths = {Text("mia", [f"q{n}"]).length() for n in range(200)}
    assert min(lengths) >= 20 and max(lengths) <= 300 and len(lengths) > 100
    prompt = Text("mia", split("write 7 words"))
    prompt.add("write")  # its own words do not change its mind
    assert prompt.length() == 7


def test_a_copy_can_be_written_on_without_the_original():
    first = Text("mia", LONG, public=100)
    first.add("one")
    second = first.copy()
    assert (second.asked, second.public, second.owner, second.words) == (350, 100, "mia", first.words)
    second.add("two")
    assert len(first.words) == 351 and first.write() != second.write()


def test_the_words_of_the_model_are_all_different():
    assert len(set(VOCABULARY)) == len(VOCABULARY) == 113


def test_a_drawn_prompt_has_the_names_of_its_beginning_and_then_its_own():
    a, b = Drawn(350, 5, "a", "acme", 2), Drawn(350, 5, "b", "acme", 2)
    assert names(a)[:2] == names(b)[:2] and names(a)[2] != names(b)[2]
    assert a.copy() is a and a.length() == 5


def fill(memory, prompt, tokens):
    """What a server does with a prompt: take the room, read, and give names to the full blocks."""
    known = memory.known(prompt, (tokens - 1) // BLOCK)
    memory.use(prompt, 0, known)
    memory.grow(tokens - known * BLOCK)
    memory.publish(prompt, known, tokens // BLOCK)
    return tokens // BLOCK, tokens % BLOCK


def test_two_requests_with_one_beginning_hold_it_once():
    memory = Memory(1_000)
    a, b = Drawn(250, 1, "a", "acme", 2), Drawn(250, 1, "b", "acme", 2)
    first = fill(memory, a, 250)
    assert memory.known(b, 2) == 2 and memory.cost(b, 250, 2) == 50
    second = fill(memory, b, 250)
    assert memory.held == memory.used == 300 and memory.free == 700
    memory.leave(a, *first)
    assert memory.held == 250
    memory.leave(b, *second)
    assert (memory.held, memory.used, memory.private) == (0, 200, 0)
    # The kept blocks count as free. A request that uses them again has to pay for them, or the room would be sold twice.
    assert memory.free == 1_000 and memory.cost(a, 250, 2) == 250


def test_two_who_read_the_same_at_the_same_time_keep_one_copy():
    memory = Memory(1_000)
    a, b = Drawn(200, 1, "same"), Drawn(200, 1, "same")
    memory.grow(400)
    memory.publish(a, 0, 2)
    memory.publish(b, 0, 2)
    assert memory.held == 200 and memory.private == 0 and memory.peak == 400


def test_the_block_that_was_not_used_for_the_longest_time_goes_first_and_the_end_before_the_beginning():
    memory = Memory(600)
    old, new = Drawn(300, 1, "old"), Drawn(200, 1, "new")
    memory.leave(old, *fill(memory, old, 300))
    memory.leave(new, *fill(memory, new, 200))
    memory.grow(200)
    assert memory.evicted == 1 and memory.known(old, 3) == 2 and memory.known(new, 2) == 2
    memory.grow(200)
    assert memory.known(old, 3) == 0 and memory.known(new, 2) == 2 and memory.used == 600


def test_whatever_happens_the_memory_is_never_over_its_limit():
    for seed in range(20):
        rng, memory, here = random.Random(seed), Memory(3_000), []
        for _ in range(400):
            prompt, tokens = Drawn(0, 1, rng.randrange(12), rng.randrange(3), rng.randrange(4)), rng.randint(1, 900)
            known = memory.known(prompt, (tokens - 1) // BLOCK)
            if memory.cost(prompt, tokens, known) <= memory.free:
                here.append((prompt, *fill(memory, prompt, tokens)))
            elif here:
                memory.leave(*here.pop(rng.randrange(len(here))))
            users = Counter(prompt.name(n) for prompt, blocks, _ in here for n in range(blocks))
            assert {name: n for name, n in memory.blocks.items() if n} == users
            assert memory.used <= 3_000 and memory.held == sum(p for *_, p in here) + BLOCK * len(users)
        for one in here:
            memory.leave(*one)
        assert memory.held == memory.private == 0 and memory.peak <= 3_000
