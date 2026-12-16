//! Data structures: containers that organise values so that some operations
//! are cheap. Each submodule is one lesson with its own `README.md`.
//!
//! All fifteen topics are declared here, built or not, so adding a lesson
//! never touches this file: the not-yet-built ones are placeholder modules
//! (a doc comment only) that the lesson's author fills in.
//!
//! Built: [`array`](mod@array), [`linkedlist`], [`stack`], [`queue`],
//! [`binarysearchtree`]. Coming: [`hashtable`], [`heap`], [`binarytree`],
//! [`balancedtree`], [`trie`], [`graph`], [`disjointset`], [`rangequery`],
//! [`string`], [`matrix`].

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
