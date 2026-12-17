"""Integration: Flyweight + Composite.

Two regions of a map are separate forests that share one TreeFactory
(Flyweight), so a type used in both regions exists once. The map is exported
as a file tree (Composite): one directory per region and one file per tree
whose size is the length of its drawn line.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from structural.composite import Directory, File
from structural.flyweight import Forest, TreeFactory

pytestmark = pytest.mark.integration


def export(name: str, forest: Forest) -> Directory:
    region = Directory(name)
    for i, line in enumerate(forest.draw()):
        region.add(File(f"tree-{i}.txt", len(line)))
    return region


def test_regions_share_tree_types_and_export_as_a_tree() -> None:
    factory = TreeFactory()
    north, south = Forest(factory), Forest(factory)
    for x in range(3):
        north.plant_tree(x, 0, "Pine", "green", "needles")
    south.plant_tree(0, 9, "Pine", "green", "needles")
    south.plant_tree(1, 9, "Birch", "white", "papery")

    assert factory.type_count() == 2  # five trees, two shared types
    assert north.factory.types()[0] is south.factory.types()[0]

    world = Directory("world")
    world.add(export("north", north))
    world.add(export("south", south))
    lines = north.draw() + south.draw()
    assert world.size() == sum(len(line) for line in lines)
    assert world.file_count() == 5
    assert world.listing()[:2] == ["world/ (155 B)", "  north/ (93 B)"]
    assert world.find_by_extension("txt")[-1] == "world/south/tree-1.txt"
