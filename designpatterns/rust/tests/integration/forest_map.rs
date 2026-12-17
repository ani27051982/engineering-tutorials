//! Flyweight + composite: two regions are forests sharing one tree factory,
//! so a type used in both exists once; the map is exported as a file tree
//! with one file per tree, sized by the length of its drawn line.
//!
//! Author: Animesh Kumar Dubey

use std::rc::Rc;

use designpatterns::structural::composite::{Directory, File, Node};
use designpatterns::structural::flyweight::{Forest, TreeFactory};

fn export(name: &str, forest: &Forest) -> Rc<Directory> {
    let region = Directory::new(name).unwrap();
    for (i, line) in forest.draw().iter().enumerate() {
        let file = File::new(&format!("tree-{i}.txt"), line.len() as u64).unwrap();
        region.add(file).unwrap();
    }
    region
}

#[test]
fn regions_share_tree_types_and_export_as_a_tree() {
    let factory = Rc::new(TreeFactory::new());
    let mut north = Forest::with_factory(Rc::clone(&factory));
    let mut south = Forest::with_factory(Rc::clone(&factory));
    for x in 0..3 {
        north.plant_tree(x, 0, "Pine", "green", "needles").unwrap();
    }
    let south_pine = south.plant_tree(0, 9, "Pine", "green", "needles").unwrap();
    south.plant_tree(1, 9, "Birch", "white", "papery").unwrap();

    assert_eq!(factory.type_count(), 2); // five trees, two shared types
    assert!(Rc::ptr_eq(&factory.types()[0], south_pine.tree_type()));

    let world = Directory::new("world").unwrap();
    world.add(export("north", &north)).unwrap();
    world.add(export("south", &south)).unwrap();
    let total: usize = north
        .draw()
        .iter()
        .chain(&south.draw())
        .map(String::len)
        .sum();
    assert_eq!(world.size(), total as u64);
    assert_eq!(world.file_count(), 5);
    assert_eq!(world.listing()[..2], ["world/ (155 B)", "  north/ (93 B)"]);
    assert_eq!(
        world.find_by_extension("txt").last().map(String::as_str),
        Some("world/south/tree-1.txt")
    );
}
