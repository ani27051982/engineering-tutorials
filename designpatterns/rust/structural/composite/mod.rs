//! # Composite
//!
//! A small file system. [`File`] (a leaf with a size in bytes) and
//! [`Directory`] (a composite with children) share one [`Node`] trait, so code
//! that asks for a size, a file count, a search or a listing never needs to
//! know whether it holds one file or a whole tree.
//!
//! Nodes live in `Rc`s: a directory owns its children through
//! `Rc<dyn Node>`, and a caller may keep its own handle to a node it added
//! (the fixtures do). Children sit in a `RefCell` so [`Node::add`] can take
//! `&self`; the tree rules below keep it a tree, so no `Rc` cycle can leak.
//!
//! Behaviour matches `designpatterns/fixtures/regression/composite.json`.
//!
//! ```
//! use designpatterns::structural::composite::{Directory, File, Node};
//! let root = Directory::new("root").unwrap();
//! let docs = Directory::new("docs").unwrap();
//! docs.add(File::new("a.txt", 40).unwrap()).unwrap();
//! root.add(docs).unwrap();
//! root.add(File::new("c.txt", 5).unwrap()).unwrap();
//! assert_eq!(root.size(), 45);
//! assert_eq!(root.find_by_extension("txt"), ["root/c.txt", "root/docs/a.txt"]);
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell};
use std::fmt;
use std::rc::Rc;

/// Why creating a node or adding a child failed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum FsError {
    /// The name is blank or contains `/`. (A size is a `u64`, so a negative
    /// size cannot even be written.)
    InvalidName(String),
    /// [`Node::add`] on a file.
    NotADirectory(String),
    /// Adding a directory to itself or to one of its descendants.
    Cycle(String),
    /// The child is already inside a directory.
    HasParent(String),
    /// The directory already has a child with this name.
    DuplicateName(String),
}

impl fmt::Display for FsError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            FsError::InvalidName(n) => write!(f, "invalid node name {n:?}"),
            FsError::NotADirectory(n) => write!(f, "{n} is a file and cannot have children"),
            FsError::Cycle(n) => write!(f, "adding {n} would make a directory contain itself"),
            FsError::HasParent(n) => write!(f, "{n} is already inside a directory"),
            FsError::DuplicateName(n) => write!(f, "the directory already has a child named {n}"),
        }
    }
}

impl std::error::Error for FsError {}

mod private {
    use std::cell::Cell;

    /// Seals [`super::Node`]: only this module's types implement it, because
    /// [`super::Directory`]'s checks rely on every node keeping the rules.
    pub trait Sealed {
        /// The "already inside a directory" flag.
        fn parent_flag(&self) -> &Cell<bool>;
    }
}

/// The component: what files and directories have in common.
pub trait Node: private::Sealed + fmt::Debug {
    /// The node's own name (not a path).
    fn name(&self) -> &str;
    /// `true` for a [`Directory`].
    fn is_directory(&self) -> bool;
    /// Bytes: a file's own size, a directory's total (0 when empty).
    fn size(&self) -> u64;
    /// 1 for a file; the number of files below a directory.
    fn file_count(&self) -> usize;
    /// The children in ordinal name order (empty for a file). A copy, so
    /// callers cannot bypass [`Node::add`].
    fn children(&self) -> Vec<Rc<dyn Node>>;
    /// Attaches `child`.
    ///
    /// # Errors
    /// On a file always [`FsError::NotADirectory`]; on a directory, in this
    /// order, [`FsError::Cycle`], [`FsError::HasParent`],
    /// [`FsError::DuplicateName`]. A failed add changes nothing.
    fn add(&self, child: Rc<dyn Node>) -> Result<(), FsError>;

    /// Whether the node is already inside a directory.
    fn has_parent(&self) -> bool {
        self.parent_flag().get()
    }

    /// Whether `node` is this very node (identity, not an equal name) or is
    /// somewhere below it.
    fn contains(&self, node: &dyn Node) -> bool {
        same_node(self.as_dyn_ptr(), node) || self.children().iter().any(|c| c.contains(node))
    }

    /// Paths of the files whose extension is `ext` (case-sensitive, no dot),
    /// in listing order, starting with this node's name: `home/notes/todo.txt`.
    fn find_by_extension(&self, ext: &str) -> Vec<String> {
        let mut out = Vec::new();
        collect(self.as_dyn_ptr(), ext, "", &mut out);
        out
    }

    /// One line per node in pre-order, two spaces of indent per level:
    /// `src/ (150 B)`, `  main.go (120 B)`.
    fn listing(&self) -> Vec<String> {
        let mut out = Vec::new();
        lines(self.as_dyn_ptr(), 0, &mut out);
        out
    }

    #[doc(hidden)]
    /// Upcast helper for the provided methods (a `&Self` cannot become a
    /// `&dyn Node` inside a trait default method on its own).
    fn as_dyn_ptr(&self) -> &dyn Node;
}

/// Identity by address. Comparing `&dyn` pointers directly would also compare
/// vtable pointers, which may differ for the same object.
fn same_node(a: &dyn Node, b: &dyn Node) -> bool {
    std::ptr::addr_eq(a as *const dyn Node, b as *const dyn Node)
}

fn collect(node: &dyn Node, ext: &str, prefix: &str, out: &mut Vec<String>) {
    if node.is_directory() {
        let here = format!("{prefix}{}/", node.name());
        for child in node.children() {
            collect(child.as_ref(), ext, &here, out);
        }
    } else if extension(node.name()) == Some(ext) {
        out.push(format!("{prefix}{}", node.name()));
    }
}

fn lines(node: &dyn Node, depth: usize, out: &mut Vec<String>) {
    let indent = "  ".repeat(depth);
    if node.is_directory() {
        out.push(format!("{indent}{}/ ({} B)", node.name(), node.size()));
        for child in node.children() {
            lines(child.as_ref(), depth + 1, out);
        }
    } else {
        out.push(format!("{indent}{} ({} B)", node.name(), node.size()));
    }
}

/// The text after the last dot. A name without a dot, or whose only dot is
/// the first character (`.txt`), has no extension.
fn extension(name: &str) -> Option<&str> {
    match name.rfind('.') {
        Some(dot) if dot > 0 => Some(&name[dot + 1..]),
        _ => None,
    }
}

fn check_name(name: &str) -> Result<String, FsError> {
    if name.trim().is_empty() || name.contains('/') {
        Err(FsError::InvalidName(name.to_string()))
    } else {
        Ok(name.to_string())
    }
}

/// The leaf.
#[derive(Debug)]
pub struct File {
    name: String,
    size: u64,
    attached: Cell<bool>,
}

impl File {
    /// A file of `size_bytes` bytes.
    ///
    /// # Errors
    /// [`FsError::InvalidName`] for a blank name or one containing `/`.
    pub fn new(name: &str, size_bytes: u64) -> Result<Rc<File>, FsError> {
        Ok(Rc::new(File {
            name: check_name(name)?,
            size: size_bytes,
            attached: Cell::new(false),
        }))
    }
}

impl private::Sealed for File {
    fn parent_flag(&self) -> &Cell<bool> {
        &self.attached
    }
}

impl Node for File {
    fn name(&self) -> &str {
        &self.name
    }
    fn is_directory(&self) -> bool {
        false
    }
    fn size(&self) -> u64 {
        self.size
    }
    fn file_count(&self) -> usize {
        1
    }
    fn children(&self) -> Vec<Rc<dyn Node>> {
        Vec::new()
    }
    /// Keeping `add` on the trait (the "transparent" composite) spares callers
    /// a type check; a file refuses at run time.
    fn add(&self, _child: Rc<dyn Node>) -> Result<(), FsError> {
        Err(FsError::NotADirectory(self.name.clone()))
    }
    fn as_dyn_ptr(&self) -> &dyn Node {
        self
    }
}

/// The composite: it answers every question by asking its children.
#[derive(Debug)]
pub struct Directory {
    name: String,
    children: RefCell<Vec<Rc<dyn Node>>>,
    attached: Cell<bool>,
}

impl Directory {
    /// An empty directory.
    ///
    /// # Errors
    /// [`FsError::InvalidName`] for a blank name or one containing `/`.
    pub fn new(name: &str) -> Result<Rc<Directory>, FsError> {
        Ok(Rc::new(Directory {
            name: check_name(name)?,
            children: RefCell::new(Vec::new()),
            attached: Cell::new(false),
        }))
    }
}

impl private::Sealed for Directory {
    fn parent_flag(&self) -> &Cell<bool> {
        &self.attached
    }
}

impl Node for Directory {
    fn name(&self) -> &str {
        &self.name
    }
    fn is_directory(&self) -> bool {
        true
    }
    fn size(&self) -> u64 {
        self.children.borrow().iter().map(|c| c.size()).sum()
    }
    fn file_count(&self) -> usize {
        self.children.borrow().iter().map(|c| c.file_count()).sum()
    }
    fn children(&self) -> Vec<Rc<dyn Node>> {
        let mut out = self.children.borrow().clone();
        // `str` ordering is byte order, which for UTF-8 is code point order:
        // "Build" < "README" < "app.bin" everywhere, unlike a locale collation.
        out.sort_by(|a, b| a.name().cmp(b.name()));
        out
    }
    fn add(&self, child: Rc<dyn Node>) -> Result<(), FsError> {
        // Checking only "child is self" is not enough: adding an ancestor also
        // closes a cycle, and size() would then recurse forever.
        if child.contains(self) {
            return Err(FsError::Cycle(child.name().to_string()));
        }
        if child.has_parent() {
            return Err(FsError::HasParent(child.name().to_string()));
        }
        if self
            .children
            .borrow()
            .iter()
            .any(|c| c.name() == child.name())
        {
            return Err(FsError::DuplicateName(child.name().to_string()));
        }
        child.parent_flag().set(true);
        self.children.borrow_mut().push(child);
        Ok(())
    }
    fn as_dyn_ptr(&self) -> &dyn Node {
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sizes_and_counts_roll_up() {
        let root = Directory::new("root").unwrap();
        let docs = Directory::new("docs").unwrap();
        let empty = Directory::new("empty").unwrap();
        docs.add(File::new("a.txt", 40).unwrap()).unwrap();
        docs.add(File::new("b.md", 60).unwrap()).unwrap();
        root.add(docs.clone()).unwrap();
        root.add(File::new("c.txt", 5).unwrap()).unwrap();
        root.add(empty.clone()).unwrap();
        assert_eq!((root.size(), docs.size(), empty.size()), (105, 100, 0));
        assert_eq!((root.file_count(), empty.file_count()), (3, 0));
    }

    #[test]
    fn leaf_and_composite_share_the_trait() {
        let nodes: Vec<Rc<dyn Node>> =
            vec![File::new("a.txt", 3).unwrap(), Directory::new("d").unwrap()];
        assert!(!nodes[0].is_directory() && nodes[1].is_directory());
        assert_eq!(nodes[0].listing(), ["a.txt (3 B)"]);
        assert_eq!(nodes[1].listing(), ["d/ (0 B)"]);
    }

    #[test]
    fn listing_is_sorted_ordinally_and_indented() {
        let project = Directory::new("project").unwrap();
        let src = Directory::new("src").unwrap();
        let build = Directory::new("Build").unwrap();
        src.add(File::new("util.go", 30).unwrap()).unwrap();
        src.add(File::new("main.go", 120).unwrap()).unwrap();
        build.add(File::new("app.bin", 2048).unwrap()).unwrap();
        project.add(src).unwrap();
        project.add(File::new("README", 7).unwrap()).unwrap();
        project.add(build).unwrap();
        assert_eq!(
            project.listing(),
            [
                "project/ (2205 B)",
                "  Build/ (2048 B)",
                "    app.bin (2048 B)",
                "  README (7 B)",
                "  src/ (150 B)",
                "    main.go (120 B)",
                "    util.go (30 B)"
            ]
        );
    }

    #[test]
    fn find_by_extension_uses_the_last_dot() {
        let home = Directory::new("home").unwrap();
        let notes = Directory::new("notes").unwrap();
        notes.add(File::new("todo.txt", 1).unwrap()).unwrap();
        notes.add(File::new("notes.txt.bak", 2).unwrap()).unwrap();
        home.add(notes).unwrap();
        for name in ["archive.tar.gz", ".txt", "Makefile"] {
            home.add(File::new(name, 1).unwrap()).unwrap();
        }
        assert_eq!(home.find_by_extension("txt"), ["home/notes/todo.txt"]);
        assert_eq!(home.find_by_extension("gz"), ["home/archive.tar.gz"]);
        assert!(home.find_by_extension("tar").is_empty());
        assert!(home.find_by_extension("TXT").is_empty());
        assert_eq!(
            File::new("plan.txt", 1).unwrap().find_by_extension("txt"),
            ["plan.txt"]
        );
    }

    #[test]
    fn invalid_names() {
        for name in ["", "   ", "a/b"] {
            assert_eq!(
                File::new(name, 1).unwrap_err(),
                FsError::InvalidName(name.into())
            );
            assert!(Directory::new(name).is_err());
        }
        assert_eq!(File::new("zero", 0).unwrap().size(), 0);
    }

    #[test]
    fn adding_to_a_file_fails() {
        let f = File::new("a.txt", 1).unwrap();
        assert_eq!(
            f.add(File::new("b.txt", 2).unwrap()),
            Err(FsError::NotADirectory("a.txt".into()))
        );
    }

    #[test]
    fn a_directory_cannot_contain_itself() {
        let a = Directory::new("a").unwrap();
        let b = Directory::new("b").unwrap();
        let c = Directory::new("c").unwrap();
        assert_eq!(a.add(a.clone()), Err(FsError::Cycle("a".into())));
        a.add(b.clone()).unwrap();
        b.add(c.clone()).unwrap();
        assert_eq!(c.add(a.clone()), Err(FsError::Cycle("a".into())));
        assert!(a.contains(c.as_ref()) && !c.contains(a.as_ref()));
        assert!(c.has_parent() && !a.has_parent());
    }

    #[test]
    fn one_parent_and_unique_names() {
        let x = Directory::new("x").unwrap();
        let y = Directory::new("y").unwrap();
        let f = File::new("f.txt", 10).unwrap();
        x.add(f.clone()).unwrap();
        assert_eq!(y.add(f), Err(FsError::HasParent("f.txt".into())));
        assert_eq!(
            x.add(File::new("f.txt", 99).unwrap()),
            Err(FsError::DuplicateName("f.txt".into()))
        );
        assert_eq!((x.size(), y.size()), (10, 0));
    }

    #[test]
    fn identity_not_equal_names() {
        let d = Directory::new("d").unwrap();
        let twin = File::new("same", 1).unwrap();
        d.add(File::new("same", 1).unwrap()).unwrap();
        assert!(!d.contains(twin.as_ref()));
    }
}
