//! # Sliding window
//!
//! Keep a contiguous window over a sequence and slide its ends forward,
//! updating the answer incrementally instead of recomputing it for every
//! window. Both ends only move forward, so each element enters and leaves
//! the window once: O(n) instead of O(n²) or O(n·k).
//!
//! * **Fixed size** (`maxsumsubarray`): both ends move together.
//! * **Variable size** (the other two): the right end grows the window, the
//!   left end shrinks it while (or until) a condition holds.
//!
//! | Module | Function | Time | Extra space |
//! |---|---|---|---|
//! | [`maxsumsubarray`] | `max_sum_subarray` | O(n) | O(1) |
//! | [`longestsubstringwithoutrepeats`] | `longest_substring_without_repeats` | O(n) | O(1) (256-entry table) |
//! | [`minimumwindowsubstring`] | `minimum_window_substring` | O(\|s\| + \|t\|) | O(1) (256-entry table) |
//!
//! Author: Animesh Kumar Dubey

pub mod longestsubstringwithoutrepeats;
pub mod maxsumsubarray;
pub mod minimumwindowsubstring;
