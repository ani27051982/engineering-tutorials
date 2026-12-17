//! Data structures: containers that organise values so that some operations
//! are cheap. Each submodule is one lesson with its own `README.md`.
//!
//! All fifteen topics are declared here, so adding a variant to a topic
//! (a new file declared in that topic's own `mod.rs`) never touches this
//! file.
//!
//! Topics: [`array`](mod@array), [`linkedlist`], [`stack`], [`queue`],
//! [`binarysearchtree`], [`hashtable`], [`heap`], [`binarytree`],
//! [`balancedtree`], [`trie`], [`graph`], [`disjointset`], [`rangequery`],
//! [`string`], [`matrix`].
//!
//! Author: Animesh Kumar Dubey

pub mod array;
pub mod balancedtree;
pub mod binarysearchtree;
pub mod binarytree;
pub mod disjointset;
pub mod graph;
pub mod hashtable;
pub mod heap;
pub mod linkedlist;
pub mod matrix;
pub mod queue;
pub mod rangequery;
pub mod stack;
pub mod string;
pub mod trie;
