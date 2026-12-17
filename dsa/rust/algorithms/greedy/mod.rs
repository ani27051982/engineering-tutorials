//! # Greedy algorithms
//!
//! Make the locally best choice at each step and never undo it. That is
//! correct only when the problem has the **greedy-choice property** (some
//! optimal answer starts with the greedy choice) and **optimal
//! substructure** (what remains is a smaller instance of the same problem).
//! Each lesson's docs give the exchange argument that proves it.
//!
//! | Module | Function | Time |
//! |---|---|---|
//! | [`activityselection`] | `activity_selection` | O(n log n) |
//! | [`fractionalknapsack`] | `fractional_knapsack` | O(n log n) |
//! | [`huffmancoding`] | `huffman_codes`, `huffman_total_bits` | O(n log n) |
//! | [`jobsequencing`] | `job_sequencing` | O(n log n) sort + O(n² log n) worst-case slot search |
//!
//! Author: Animesh Kumar Dubey

pub mod activityselection;
pub mod fractionalknapsack;
pub mod huffmancoding;
pub mod jobsequencing;
