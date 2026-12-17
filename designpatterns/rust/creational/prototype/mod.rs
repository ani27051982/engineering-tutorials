//! # Prototype
//!
//! New objects are made by copying a configured "prototype" instead of
//! building them from scratch. A [`PrototypeRegistry`] stores named templates
//! and hands out independent copies.
//!
//! ## The Rust twist: `Clone` is deep, *unless* you share
//!
//! `#[derive(Clone)]` on a struct of owned data (`String`, `Vec`, maps)
//! already makes a deep copy. The trap is shared ownership: cloning an
//! `Rc<RefCell<T>>` copies the *pointer*, so the clone and the original keep
//! editing the same `T`. [`Document`] holds its [`Style`] in an
//! `Rc<RefCell<..>>` on purpose (several sections of a real editor might
//! share one style), and [`Prototype::deep_clone`] shows how to cut that link.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::BTreeMap;
use std::rc::Rc;

/// Anything that can produce a fully independent copy of itself.
pub trait Prototype {
    /// Returns a copy that shares no mutable state with `self`.
    fn deep_clone(&self) -> Self;
}

/// Visual style of a document. Shared through `Rc<RefCell<Style>>`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Style {
    /// Font family, e.g. `"Serif"`.
    pub font: String,
    /// Font size in points.
    pub size: u32,
}

/// One section of a document: a heading and its paragraphs.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Section {
    /// Section heading.
    pub heading: String,
    /// Paragraph texts in order.
    pub paragraphs: Vec<String>,
}

/// A document with nested, mutable data: tags, sections, metadata and a
/// shared style.
///
/// `derive(Clone)` here is a *shallow-for-style* copy (the `Rc` is shared);
/// use [`Prototype::deep_clone`] for a fully independent copy.
#[derive(Debug, Clone)]
pub struct Document {
    /// Document title.
    pub title: String,
    /// Free-form tags.
    pub tags: Vec<String>,
    /// Sections in reading order.
    pub sections: Vec<Section>,
    /// Arbitrary key/value metadata (sorted for deterministic output).
    pub metadata: BTreeMap<String, String>,
    /// Style, shared by reference so that one change restyles every holder.
    pub style: Rc<RefCell<Style>>,
}

impl Document {
    /// A new empty document with the given title and style.
    pub fn new(title: &str, font: &str, size: u32) -> Self {
        Document {
            title: title.to_string(),
            tags: Vec::new(),
            sections: Vec::new(),
            metadata: BTreeMap::new(),
            style: Rc::new(RefCell::new(Style {
                font: font.to_string(),
                size,
            })),
        }
    }

    /// Adds a section and returns `self` for chaining.
    pub fn with_section(mut self, heading: &str, paragraphs: &[&str]) -> Self {
        self.sections.push(Section {
            heading: heading.to_string(),
            paragraphs: paragraphs.iter().map(|p| p.to_string()).collect(),
        });
        self
    }

    /// Adds a tag and returns `self` for chaining.
    pub fn with_tag(mut self, tag: &str) -> Self {
        self.tags.push(tag.to_string());
        self
    }

    /// The current font (reads through the shared style).
    pub fn font(&self) -> String {
        self.style.borrow().font.clone()
    }

    /// Changes the font (writes through the shared style).
    pub fn set_font(&self, font: &str) {
        self.style.borrow_mut().font = font.to_string();
    }
}

impl Prototype for Document {
    /// Copies every field, and gives the copy its **own** `Style` instead of
    /// another pointer to the original one.
    fn deep_clone(&self) -> Self {
        Document {
            // These are owned values, so `clone` already copies them deeply.
            title: self.title.clone(),
            tags: self.tags.clone(),
            sections: self.sections.clone(),
            metadata: self.metadata.clone(),
            // The one field that needs care: clone the *value* inside the Rc.
            style: Rc::new(RefCell::new(self.style.borrow().clone())),
        }
    }
}

/// Named templates that hand out deep copies.
///
/// ```
/// use designpatterns::creational::prototype::{Document, PrototypeRegistry};
/// let mut registry = PrototypeRegistry::new();
/// registry.register("memo", Document::new("Memo", "Sans", 11).with_tag("internal"));
/// let mut copy = registry.create("memo").unwrap();
/// copy.title = "Q3 plan".into();
/// assert_eq!(registry.create("memo").unwrap().title, "Memo");
/// ```
#[derive(Debug)]
pub struct PrototypeRegistry<T: Prototype> {
    prototypes: BTreeMap<String, T>,
}

impl<T: Prototype> Default for PrototypeRegistry<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T: Prototype> PrototypeRegistry<T> {
    /// An empty registry.
    pub fn new() -> Self {
        PrototypeRegistry {
            prototypes: BTreeMap::new(),
        }
    }

    /// Stores (or replaces) the template under `name`.
    pub fn register(&mut self, name: &str, prototype: T) {
        self.prototypes.insert(name.to_string(), prototype);
    }

    /// A deep copy of the template, or `None` if `name` is unknown.
    /// The stored template is never handed out, so callers cannot change it.
    pub fn create(&self, name: &str) -> Option<T> {
        self.prototypes.get(name).map(Prototype::deep_clone)
    }

    /// Registered template names in alphabetical order.
    pub fn names(&self) -> Vec<String> {
        self.prototypes.keys().cloned().collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> Document {
        let mut doc = Document::new("Report", "Serif", 12)
            .with_tag("draft")
            .with_section("Intro", &["Hello"]);
        doc.metadata.insert("author".into(), "ann".into());
        doc
    }

    #[test]
    fn deep_clone_copies_every_field() {
        let original = sample();
        let copy = original.deep_clone();
        assert_eq!(copy.title, original.title);
        assert_eq!(copy.tags, original.tags);
        assert_eq!(copy.sections, original.sections);
        assert_eq!(copy.metadata, original.metadata);
        assert_eq!(*copy.style.borrow(), *original.style.borrow());
    }

    #[test]
    fn mutating_the_clone_leaves_the_original_untouched() {
        let original = sample();
        let mut copy = original.deep_clone();
        copy.title.push_str(" v2");
        copy.tags.push("final".into());
        copy.sections[0].paragraphs.push("More".into());
        copy.metadata.insert("author".into(), "bob".into());
        copy.set_font("Mono");

        assert_eq!(original.title, "Report");
        assert_eq!(original.tags, vec!["draft"]);
        assert_eq!(original.sections[0].paragraphs, vec!["Hello"]);
        assert_eq!(original.metadata["author"], "ann");
        assert_eq!(original.font(), "Serif");
        assert!(!Rc::ptr_eq(&original.style, &copy.style));
    }

    #[test]
    fn derived_clone_shares_the_style_pointer() {
        // This is the pitfall deep_clone exists to avoid.
        let original = sample();
        let shallow = original.clone();
        shallow.set_font("Mono");
        assert_eq!(original.font(), "Mono");
        assert!(Rc::ptr_eq(&original.style, &shallow.style));
    }

    #[test]
    fn registry_hands_out_independent_copies() {
        let mut registry = PrototypeRegistry::new();
        registry.register("report", sample());
        let mut a = registry.create("report").unwrap();
        let b = registry.create("report").unwrap();
        a.tags.clear();
        a.set_font("Mono");
        assert_eq!(b.tags, vec!["draft"]);
        assert_eq!(b.font(), "Serif");
        assert_eq!(registry.create("report").unwrap().font(), "Serif");
    }

    #[test]
    fn registry_unknown_name_is_none() {
        let mut registry: PrototypeRegistry<Document> = PrototypeRegistry::new();
        assert!(registry.create("nope").is_none());
        registry.register("b", sample());
        registry.register("a", sample());
        assert_eq!(registry.names(), vec!["a", "b"]);
    }
}
