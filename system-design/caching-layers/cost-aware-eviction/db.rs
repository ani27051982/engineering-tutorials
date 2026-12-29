//! The database: rows with a version, a size and a rebuild cost.
//!
//! It is simulated. Every row of the catalogue exists from the start with a
//! size between 200 B and 200 KB and a cost between 1 ms and 2 s (the same
//! functions as the mixed trace). The cost is what the query *would* take;
//! it is counted, and only waited for if asked.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::IdMap;
use crate::trace::{mixed_cost_us, mixed_size, CATALOGUE};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::thread;
use std::time::Duration;

/// One version of a row.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Row {
    /// 1 for the original row, one more per write.
    pub version: u64,
    /// The value.
    pub value: String,
    /// Time to rebuild it, in microseconds.
    pub cost_us: u64,
}

/// The simulated database.
#[derive(Debug, Default)]
pub struct Database {
    written: Mutex<IdMap<u64, Arc<Row>>>,
    wait: bool,
}

/// The original row of item `id`: a recognisable text padded to its size.
fn original(id: u64) -> Row {
    let mut value = format!("item-{id} v1 ");
    // Not a format width: those stop at 65,535 and rows are larger.
    value.extend(std::iter::repeat_n(
        '.',
        mixed_size(id) as usize - value.len(),
    ));
    Row {
        version: 1,
        value,
        cost_us: mixed_cost_us(id),
    }
}

impl Database {
    /// A database whose queries take their time only if `wait` is set.
    pub fn new(wait: bool) -> Self {
        Database {
            wait,
            ..Database::default()
        }
    }

    fn rows(&self) -> MutexGuard<'_, IdMap<u64, Arc<Row>>> {
        self.written.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// Whether there is an item `id`.
    pub fn exists(&self, id: u64) -> bool {
        (1..=CATALOGUE).contains(&id)
    }

    /// Read a row; `None` if there is no such item.
    pub fn read(&self, id: u64) -> Option<Arc<Row>> {
        if !self.exists(id) {
            return None;
        }
        let written = self.rows().get(&id).cloned();
        let row = written.unwrap_or_else(|| Arc::new(original(id)));
        if self.wait {
            thread::sleep(Duration::from_micros(row.cost_us));
        }
        Some(row)
    }

    /// The current version of an existing row, without the cost of a query.
    pub fn version(&self, id: u64) -> u64 {
        self.rows().get(&id).map_or(1, |r| r.version)
    }

    /// Replace a row's value (and its cost, if given); returns the new row,
    /// or `None` if there is no such item.
    pub fn write(&self, id: u64, value: String, cost_us: Option<u64>) -> Option<Arc<Row>> {
        if !self.exists(id) {
            return None;
        }
        let mut rows = self.rows();
        let row = Arc::new(Row {
            version: rows.get(&id).map_or(1, |r| r.version) + 1,
            value,
            cost_us: cost_us.unwrap_or_else(|| mixed_cost_us(id)),
        });
        rows.insert(id, row.clone());
        Some(row)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Instant;

    #[test]
    fn rows_have_a_size_a_cost_and_a_version() {
        let db = Database::new(false);
        let row = db.read(42).unwrap();
        assert!(row.value.starts_with("item-42 v1 ."));
        assert_eq!(row.value.len() as u64, mixed_size(42));
        assert_eq!((row.version, row.cost_us), (1, mixed_cost_us(42)));
        assert_eq!((db.read(0), db.read(CATALOGUE + 1)), (None, None));
        assert_eq!(db.write(42, "new".into(), None).unwrap().version, 2);
        let row = db.write(42, "newer".into(), Some(7)).unwrap();
        assert_eq!((row.version, row.cost_us), (3, 7));
        assert_eq!((db.version(42), db.version(43)), (3, 1));
        assert_eq!(db.read(42).unwrap().value, "newer");
        assert_eq!(db.write(0, "x".into(), None), None);
    }

    #[test]
    fn a_waiting_database_takes_the_rows_cost() {
        let db = Database::new(true);
        db.write(1, "x".into(), Some(20_000));
        let t = Instant::now();
        db.read(1);
        assert!(t.elapsed() >= Duration::from_micros(20_000));
    }
}
