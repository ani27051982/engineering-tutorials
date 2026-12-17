//! L3: the database, the source of truth.
//!
//! Every row carries a version that goes up by one on each write. The
//! caches store that version next to the value, which is what lets them
//! refuse an older value arriving late, and lets the tests and the
//! simulation tell a stale read from a fresh one: a read is **stale** if it
//! returns a version older than the newest version committed before the
//! read started ([`Database::version_at`]).
//!
//! The catalog is implicit (ids `1..=catalog` exist at version 1 with a
//! generated value) so a million-row table costs nothing until it is
//! written; written rows and their commit history are kept.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::IdMap;

/// A written row.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Row<V> {
    /// Current version.
    pub version: u64,
    /// Current value.
    pub value: V,
}

/// The database.
pub struct Database<V> {
    catalog: u64,
    seed: Box<dyn Fn(u64) -> V + Send + Sync>,
    rows: IdMap<u64, Row<V>>,
    history: IdMap<u64, Vec<(u64, u64)>>, // key -> [(version, commit_us)]
    reads: u64,
    writes: u64,
}

impl<V: Clone> Database<V> {
    /// A database where ids `1..=catalog` exist at version 1 with value
    /// `seed(id)`.
    pub fn new(catalog: u64, seed: impl Fn(u64) -> V + Send + Sync + 'static) -> Self {
        Database {
            catalog,
            seed: Box::new(seed),
            rows: IdMap::default(),
            history: IdMap::default(),
            reads: 0,
            writes: 0,
        }
    }

    /// Ids `1..=catalog` exist from the start.
    pub fn catalog(&self) -> u64 {
        self.catalog
    }

    /// Queries served (reads).
    pub fn reads(&self) -> u64 {
        self.reads
    }

    /// Writes committed.
    pub fn writes(&self) -> u64 {
        self.writes
    }

    fn current(&self, id: u64) -> Option<(u64, V)> {
        if let Some(r) = self.rows.get(&id) {
            return Some((r.version, r.value.clone()));
        }
        (id >= 1 && id <= self.catalog).then(|| (1, (self.seed)(id)))
    }

    /// Read a row (one query). `(version, Some(value))`, or `(0, None)` if
    /// the id does not exist.
    pub fn read(&mut self, id: u64) -> (u64, Option<V>) {
        self.reads += 1;
        match self.current(id) {
            Some((v, val)) => (v, Some(val)),
            None => (0, None),
        }
    }

    /// The current version without counting a query (0: does not exist).
    pub fn version(&self, id: u64) -> u64 {
        self.current(id).map_or(0, |(v, _)| v)
    }

    /// Write a row at `now_us`; returns the new version.
    pub fn write(&mut self, id: u64, value: V, now_us: u64) -> u64 {
        self.writes += 1;
        let version = self.version(id) + 1;
        self.rows.insert(id, Row { version, value });
        self.history.entry(id).or_default().push((version, now_us));
        version
    }

    /// The newest version committed at or before `t_us` (0 if the row did
    /// not exist then).
    pub fn version_at(&self, id: u64, t_us: u64) -> u64 {
        let base = if id >= 1 && id <= self.catalog { 1 } else { 0 };
        match self.history.get(&id) {
            Some(h) => match h.partition_point(|(_, at)| *at <= t_us) {
                0 => base,
                i => h[i - 1].0,
            },
            None => base,
        }
    }

    /// When `version` was committed (`None` for the seeded version 1 or a
    /// version never written).
    pub fn committed_at(&self, id: u64, version: u64) -> Option<u64> {
        self.history
            .get(&id)?
            .iter()
            .find(|(v, _)| *v == version)
            .map(|(_, at)| *at)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rows_versions_and_history() {
        let mut db = Database::new(100, |id| format!("item-{id}"));
        assert_eq!(db.read(5), (1, Some("item-5".to_string())));
        assert_eq!(db.read(500), (0, None));
        assert_eq!(db.write(5, "new".into(), 1_000), 2);
        assert_eq!(db.write(5, "newer".into(), 2_000), 3);
        assert_eq!(db.write(500, "created".into(), 3_000), 1);
        assert_eq!(db.read(5), (3, Some("newer".to_string())));
        assert_eq!((db.reads(), db.writes()), (3, 3));
        assert_eq!(db.version(5), 3);
        assert_eq!(db.version_at(5, 999), 1);
        assert_eq!(db.version_at(5, 1_000), 2);
        assert_eq!(db.version_at(5, 5_000), 3);
        assert_eq!(db.version_at(500, 2_999), 0);
        assert_eq!(db.version_at(500, 3_000), 1);
        assert_eq!(db.committed_at(5, 3), Some(2_000));
        assert_eq!(db.committed_at(5, 1), None);
    }
}
