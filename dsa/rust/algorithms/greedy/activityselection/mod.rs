//! # Activity selection
//!
//! Given activities as `[start, finish]` intervals, pick as many mutually
//! compatible ones as possible. Greedy by earliest finish time is optimal:
//! O(n log n) for the sort, then one O(n) pass.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// An activity whose start is after its finish.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct InvalidActivity {
    /// Position of the activity in the input.
    pub index: usize,
    /// Its start time.
    pub start: i64,
    /// Its finish time (smaller than `start`).
    pub finish: i64,
}

impl fmt::Display for InvalidActivity {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            f,
            "activity {} starts at {} after it finishes at {}",
            self.index, self.start, self.finish
        )
    }
}

impl std::error::Error for InvalidActivity {}

/// The largest set of mutually compatible activities, as **original
/// indices** (0-based) in pick order, which is increasing finish time.
///
/// Two activities are compatible when the later one starts at or after the
/// earlier one finishes (`start >= finish`: touching is allowed).
/// Zero-length activities and negative times are allowed.
///
/// 1. Sort the indices by `(finish, start, index)`: earliest finish first,
///    the rest only to make the answer unique.
/// 2. Take the first activity; then take every activity whose start is
///    `>=` the finish of the last one taken.
///
/// **Why it is optimal (exchange argument):** some optimal answer starts
/// with the activity that finishes first: swap it in for that answer's first
/// activity and nothing overlaps, because it finishes no later. Repeat the
/// argument on what remains after it.
///
/// O(n log n) time, O(n) extra space for the sorted index list.
///
/// # Errors
/// [`InvalidActivity`] for the first activity with `start > finish`.
///
/// ```
/// use dsa::algorithms::greedy::activityselection::activity_selection;
/// let picked = activity_selection(&[(1, 4), (3, 5), (0, 6), (5, 7), (8, 9)]).unwrap();
/// assert_eq!(picked, vec![0, 3, 4]);
/// ```
pub fn activity_selection(activities: &[(i64, i64)]) -> Result<Vec<usize>, InvalidActivity> {
    if let Some((index, &(start, finish))) = activities
        .iter()
        .enumerate()
        .find(|(_, &(start, finish))| start > finish)
    {
        return Err(InvalidActivity {
            index,
            start,
            finish,
        });
    }
    let mut order: Vec<usize> = (0..activities.len()).collect();
    // The index in the key makes the order total, so even an unstable sort
    // would give the same result.
    order.sort_by_key(|&i| (activities[i].1, activities[i].0, i));

    let mut picked = Vec::new();
    let mut last_finish = None;
    for i in order {
        let (start, finish) = activities[i];
        if last_finish.is_none_or(|last| start >= last) {
            // Record the ORIGINAL index, not the position in `order`.
            picked.push(i);
            last_finish = Some(finish);
        }
    }
    Ok(picked)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clrs_example() {
        let activities = [
            (1, 4),
            (3, 5),
            (0, 6),
            (5, 7),
            (3, 9),
            (5, 9),
            (6, 10),
            (8, 11),
            (8, 12),
            (2, 14),
            (12, 16),
        ];
        assert_eq!(activity_selection(&activities), Ok(vec![0, 3, 7, 10]));
    }

    #[test]
    fn empty_input() {
        assert_eq!(activity_selection(&[]), Ok(vec![]));
    }

    #[test]
    fn touching_activities_are_compatible() {
        assert_eq!(
            activity_selection(&[(1, 2), (2, 3), (3, 4)]),
            Ok(vec![0, 1, 2])
        );
    }

    #[test]
    fn returns_original_indices_in_finish_order() {
        assert_eq!(activity_selection(&[(5, 9), (1, 2)]), Ok(vec![1, 0]));
    }

    #[test]
    fn ties_use_start_then_index() {
        // Sorted by (finish, start, index): 1, 0, 3, 2.
        assert_eq!(
            activity_selection(&[(1, 3), (0, 3), (3, 3), (2, 3)]),
            Ok(vec![1, 2])
        );
    }

    #[test]
    fn zero_length_and_negative_times() {
        assert_eq!(activity_selection(&[(-5, -5), (-5, -1)]), Ok(vec![0, 1]));
    }

    #[test]
    fn start_after_finish_is_an_error() {
        let err = activity_selection(&[(1, 3), (4, 2)]).unwrap_err();
        assert_eq!(
            err,
            InvalidActivity {
                index: 1,
                start: 4,
                finish: 2
            }
        );
        assert_eq!(
            err.to_string(),
            "activity 1 starts at 4 after it finishes at 2"
        );
    }
}
