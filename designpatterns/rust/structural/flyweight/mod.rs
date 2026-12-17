//! # Flyweight
//!
//! A forest with many trees. The data that many trees share, a [`TreeType`]
//! (name, color, texture), is the *intrinsic* state; it is created only
//! through a [`TreeFactory`] cache, so each distinct combination exists once
//! and is shared through an `Rc`. A [`Tree`] keeps only its *extrinsic* state:
//! `x`, `y` and that `Rc`. A [`Forest`] plants trees through the factory and
//! reports how much memory the sharing saves.
//!
//! Behaviour matches `designpatterns/fixtures/regression/flyweight.json`.
//!
//! ```
//! use designpatterns::structural::flyweight::Forest;
//! let mut forest = Forest::new();
//! for x in 0..1000 {
//!     forest.plant_tree(x, 0, "Oak", "green", "rough").unwrap();
//! }
//! assert_eq!(forest.type_count(), 1);
//! assert_eq!(forest.draw()[0], "Oak [green, rough] at (0, 0)");
//! assert_eq!(forest.memory_estimate().saved, 4987);
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::HashMap;
use std::fmt;
use std::rc::Rc;

/// Bytes of a tree's coordinates in the cost model (x and y, 8 bytes each).
pub const COORDINATE_BYTES: i64 = 16;
/// Bytes of one reference to a shared [`TreeType`] (an `Rc` is one pointer).
pub const REFERENCE_BYTES: i64 = 8;

/// A tree-type field was rejected.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TreeTypeError {
    /// `name`, `color` or `texture` was empty or only whitespace.
    BlankField(&'static str),
}

impl fmt::Display for TreeTypeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            TreeTypeError::BlankField(field) => write!(f, "tree-type {field} must not be blank"),
        }
    }
}

impl std::error::Error for TreeTypeError {}

/// The flyweight: immutable intrinsic state shared by every tree of a kind.
/// Its fields are private and there are no setters, so no tree can recolour
/// every oak.
#[derive(Debug, PartialEq, Eq, Hash)]
pub struct TreeType {
    name: String,
    color: String,
    texture: String,
}

impl TreeType {
    /// The kind of tree, e.g. `"Oak"`.
    pub fn name(&self) -> &str {
        &self.name
    }
    /// The colour, e.g. `"green"`.
    pub fn color(&self) -> &str {
        &self.color
    }
    /// The bark texture, e.g. `"rough"`.
    pub fn texture(&self) -> &str {
        &self.texture
    }
    /// Renders the type at a position the caller supplies (extrinsic state):
    /// `Oak [green, rough] at (-3, 0)`.
    pub fn draw(&self, x: i64, y: i64) -> String {
        format!(
            "{} [{}, {}] at ({x}, {y})",
            self.name, self.color, self.texture
        )
    }
    /// Size of the shared data in the cost model: the three field lengths.
    pub fn intrinsic_bytes(&self) -> i64 {
        (self.name.len() + self.color.len() + self.texture.len()) as i64
    }
}

/// The factory's state. A tuple key keeps the fields apart: a concatenated
/// key would merge ("ab", "c", "d") and ("a", "bc", "d") into one type.
#[derive(Debug, Default)]
struct Cache {
    by_key: HashMap<(String, String, String), Rc<TreeType>>,
    // HashMap iteration order is random; this keeps creation order.
    order: Vec<Rc<TreeType>>,
}

/// Creates each distinct [`TreeType`] once and hands out shared `Rc`s.
/// It uses a `RefCell` inside so several forests can share one factory
/// through an `Rc<TreeFactory>` (single-threaded, like `Rc` itself).
#[derive(Debug, Default)]
pub struct TreeFactory {
    cache: RefCell<Cache>,
}

impl TreeFactory {
    /// An empty factory.
    pub fn new() -> Self {
        Self::default()
    }

    /// The shared type for these fields, created on first use.
    ///
    /// # Errors
    /// [`TreeTypeError::BlankField`] for a blank field. Fields are checked
    /// before the cache is touched, so a rejected call leaves nothing behind.
    pub fn get_tree_type(
        &self,
        name: &str,
        color: &str,
        texture: &str,
    ) -> Result<Rc<TreeType>, TreeTypeError> {
        for (field, value) in [("name", name), ("color", color), ("texture", texture)] {
            if value.trim().is_empty() {
                return Err(TreeTypeError::BlankField(field));
            }
        }
        let key = (name.to_string(), color.to_string(), texture.to_string());
        let mut cache = self.cache.borrow_mut();
        if let Some(existing) = cache.by_key.get(&key) {
            return Ok(Rc::clone(existing));
        }
        let created = Rc::new(TreeType {
            name: key.0.clone(),
            color: key.1.clone(),
            texture: key.2.clone(),
        });
        cache.by_key.insert(key, Rc::clone(&created));
        cache.order.push(Rc::clone(&created));
        Ok(created)
    }

    /// How many distinct types the factory has created.
    pub fn type_count(&self) -> usize {
        self.cache.borrow().order.len()
    }

    /// The types in creation order.
    pub fn types(&self) -> Vec<Rc<TreeType>> {
        self.cache.borrow().order.clone()
    }
}

/// The context object: a position and a reference to the shared type.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Tree {
    x: i64,
    y: i64,
    tree_type: Rc<TreeType>,
}

impl Tree {
    /// The x coordinate.
    pub fn x(&self) -> i64 {
        self.x
    }
    /// The y coordinate.
    pub fn y(&self) -> i64 {
        self.y
    }
    /// The shared type.
    pub fn tree_type(&self) -> &Rc<TreeType> {
        &self.tree_type
    }
    /// The shared type drawn at this tree's position.
    pub fn draw(&self) -> String {
        self.tree_type.draw(self.x, self.y)
    }
}

/// The cost model with and without sharing (bytes; may be negative in `saved`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct MemoryEstimate {
    /// trees x (coordinates + reference) + each type once.
    pub with_flyweight: i64,
    /// trees x (coordinates + own copy of the type data).
    pub without_flyweight: i64,
    /// `without_flyweight - with_flyweight`; negative while little is shared.
    pub saved: i64,
}

/// The client: plants trees whose types come from a factory.
#[derive(Debug)]
pub struct Forest {
    factory: Rc<TreeFactory>,
    trees: Vec<Tree>,
}

impl Default for Forest {
    fn default() -> Self {
        Self::new()
    }
}

impl Forest {
    /// An empty forest with a factory of its own.
    pub fn new() -> Self {
        Self::with_factory(Rc::new(TreeFactory::new()))
    }

    /// An empty forest using `factory`; give several forests the same one to
    /// share types between them.
    pub fn with_factory(factory: Rc<TreeFactory>) -> Self {
        Forest {
            factory,
            trees: Vec::new(),
        }
    }

    /// The factory this forest uses.
    pub fn factory(&self) -> &Rc<TreeFactory> {
        &self.factory
    }

    /// Plants a tree at `(x, y)` and returns a handle to it.
    ///
    /// # Errors
    /// [`TreeTypeError::BlankField`]; nothing is planted.
    pub fn plant_tree(
        &mut self,
        x: i64,
        y: i64,
        name: &str,
        color: &str,
        texture: &str,
    ) -> Result<Tree, TreeTypeError> {
        let tree_type = self.factory.get_tree_type(name, color, texture)?;
        let tree = Tree { x, y, tree_type };
        self.trees.push(tree.clone());
        Ok(tree)
    }

    /// Trees planted.
    pub fn tree_count(&self) -> usize {
        self.trees.len()
    }

    /// Distinct types in the factory (every forest's, if it is shared).
    pub fn type_count(&self) -> usize {
        self.factory.type_count()
    }

    /// One line per tree, in planting order.
    pub fn draw(&self) -> Vec<String> {
        self.trees.iter().map(Tree::draw).collect()
    }

    /// The cost model applied to this forest. Every type in the factory is
    /// counted once, including types only another forest uses.
    pub fn memory_estimate(&self) -> MemoryEstimate {
        let trees = self.trees.len() as i64;
        let shared: i64 = self
            .factory
            .types()
            .iter()
            .map(|t| t.intrinsic_bytes())
            .sum();
        let with_flyweight = trees * (COORDINATE_BYTES + REFERENCE_BYTES) + shared;
        let without_flyweight: i64 = self
            .trees
            .iter()
            .map(|t| COORDINATE_BYTES + t.tree_type.intrinsic_bytes())
            .sum();
        MemoryEstimate {
            with_flyweight,
            without_flyweight,
            saved: without_flyweight - with_flyweight,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn factory_returns_the_same_type() {
        let f = TreeFactory::new();
        let a = f.get_tree_type("Oak", "green", "rough").unwrap();
        let b = f.get_tree_type("Oak", "green", "rough").unwrap();
        let c = f.get_tree_type("Oak", "green", "smooth").unwrap();
        assert!(Rc::ptr_eq(&a, &b) && !Rc::ptr_eq(&a, &c));
        assert_eq!(f.type_count(), 2);
        assert_eq!(
            (a.name(), a.color(), a.texture()),
            ("Oak", "green", "rough")
        );
        assert_eq!(a.intrinsic_bytes(), 13);
    }

    #[test]
    fn fields_are_never_run_together() {
        let f = TreeFactory::new();
        let a = f.get_tree_type("ab", "c", "d").unwrap();
        let b = f.get_tree_type("a", "bc", "d").unwrap();
        assert!(!Rc::ptr_eq(&a, &b));
        assert_eq!(f.type_count(), 2);
    }

    #[test]
    fn blank_fields_create_nothing() {
        let mut forest = Forest::new();
        assert_eq!(
            forest.plant_tree(0, 0, "", "green", "rough"),
            Err(TreeTypeError::BlankField("name"))
        );
        assert_eq!(
            forest.plant_tree(0, 0, "Oak", "  ", "rough"),
            Err(TreeTypeError::BlankField("color"))
        );
        assert_eq!(
            forest.plant_tree(0, 0, "Oak", "green", "\t"),
            Err(TreeTypeError::BlankField("texture"))
        );
        assert_eq!((forest.tree_count(), forest.type_count()), (0, 0));
    }

    #[test]
    fn trees_keep_only_extrinsic_state() {
        let mut forest = Forest::new();
        let a = forest.plant_tree(1, 2, "Oak", "green", "rough").unwrap();
        let b = forest.plant_tree(-3, 0, "Oak", "green", "rough").unwrap();
        assert!(Rc::ptr_eq(a.tree_type(), b.tree_type()));
        assert_eq!((a.x(), b.y()), (1, 0));
        assert_eq!(
            forest.draw(),
            [
                "Oak [green, rough] at (1, 2)",
                "Oak [green, rough] at (-3, 0)"
            ]
        );
    }

    #[test]
    fn memory_estimate_pays_off_only_through_sharing() {
        let mut forest = Forest::new();
        forest.plant_tree(0, 0, "Oak", "green", "rough").unwrap();
        assert_eq!(
            forest.memory_estimate(),
            MemoryEstimate {
                with_flyweight: 37,
                without_flyweight: 29,
                saved: -8
            }
        );
        for i in 1..5 {
            forest.plant_tree(i, i, "Oak", "green", "rough").unwrap();
        }
        assert_eq!(
            forest.memory_estimate(),
            MemoryEstimate {
                with_flyweight: 133,
                without_flyweight: 145,
                saved: 12
            }
        );
    }

    #[test]
    fn forests_can_share_a_factory() {
        let factory = Rc::new(TreeFactory::new());
        let mut north = Forest::with_factory(Rc::clone(&factory));
        let mut south = Forest::with_factory(Rc::clone(&factory));
        let a = north.plant_tree(0, 0, "Pine", "green", "needles").unwrap();
        let b = south.plant_tree(5, 5, "Pine", "green", "needles").unwrap();
        assert!(Rc::ptr_eq(a.tree_type(), b.tree_type()));
        assert_eq!(north.type_count(), 1);
        assert!(Rc::ptr_eq(south.factory(), &factory));
    }
}
